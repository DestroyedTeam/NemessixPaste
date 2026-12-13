package com.destroyedteam.nemessixpaste.net

import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.app.EndpointInfoFactory
import com.destroyedteam.nemessixpaste.db.sync.HostInfo
import com.destroyedteam.nemessixpaste.dto.sync.SyncInfo
import com.destroyedteam.nemessixpaste.formatHostPort
import com.destroyedteam.nemessixpaste.sync.NearbyDeviceManager
import com.destroyedteam.nemessixpaste.syncv4.discovery.LocalPairingV4Beacon
import com.destroyedteam.nemessixpaste.syncv4.discovery.MdnsPairingV4BeaconRegistry
import com.destroyedteam.nemessixpaste.utils.DesktopControlUtils.ensureMinExecutionTime
import com.destroyedteam.nemessixpaste.utils.TxtRecordUtils
import com.destroyedteam.nemessixpaste.utils.getDateUtils
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import com.destroyedteam.nemessixpaste.utils.namedScope
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.util.collections.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetAddress
import javax.jmdns.JmDNS
import javax.jmdns.ServiceEvent
import javax.jmdns.ServiceInfo
import javax.jmdns.ServiceListener
import javax.jmdns.impl.util.ByteWrangler

class DesktopPasteBonjourService(
    private val appInfo: AppInfo,
    private val endpointInfoFactory: EndpointInfoFactory,
    private val nearbyDeviceManager: NearbyDeviceManager,
    private val networkInterfaceService: NetworkInterfaceService,
    private val scope: CoroutineScope = namedScope(ioDispatcher, "DesktopPasteBonjourService"),
    private val pairingV4BeaconRegistry: MdnsPairingV4BeaconRegistry? = null,
    private val localV4DeviceIdProvider: () -> String? = { null },
) : PasteBonjourService {

    companion object {
        private const val SERVICE_TYPE = "_nemessixpasteService._tcp.local."
        internal const val TXT_PAIRING_V4_TAG = "p4"
        internal const val TXT_PAIRING_V4_DEV = "dev"
        internal const val TXT_PAIRING_V4_ID = "v4id"
        internal const val TXT_PAIRING_V4_FP = "v4fp"

        private const val ACTIVE_SCAN_TIMEOUT = 3000L // jmdns.list blocking time
        private const val INTERFACE_SCAN_INTERVAL = 5000L // Throttle for heavy scan per interface
        private const val DEVICE_RESOLVE_INTERVAL = 2000L // Throttle for specific device resolution
        private const val MIN_SEARCH_DURATION = 2000L // Minimum duration for searching
        private const val CLOSE_TIMEOUT = 10000L // Maximum time to wait for close
        private const val LIFECYCLE_CLOSE_TIMEOUT = 4000L // Must stay below the app's 5s shutdown budget

        private val dateUtils = getDateUtils()
    }

    private val logger = KotlinLogging.logger {}

    // CONFLATED, not UNLIMITED: collapse intermediate interface flap bursts while keeping
    // incremental add/remove updates fast and non-blocking.
    private val actionChannel = Channel<List<NetworkInterfaceInfo>>(Channel.CONFLATED)

    private val serviceListener =
        DesktopServiceListener(
            nearbyDeviceManager = nearbyDeviceManager,
            pairingV4BeaconRegistry = pairingV4BeaconRegistry,
            localV4DeviceIdProvider = localV4DeviceIdProvider,
        )

    private val jmdnsMap: MutableMap<String, JmDNS> = ConcurrentMap()
    private val registeredServiceInfoByIp: MutableMap<String, ServiceInfo> = ConcurrentMap()
    private val registeredTxtHashByIp: MutableMap<String, Int> = ConcurrentMap()

    @Volatile
    private var latestInterfaces: List<NetworkInterfaceInfo> = emptyList()

    @Volatile
    private var activePairingV4Beacon: LocalPairingV4Beacon? = null

    private val interfaceScanThrottle: MutableMap<String, Long> = ConcurrentMap()

    private val deviceResolveThrottle: MutableMap<String, Long> = ConcurrentMap()

    init {
        scope.launch {
            networkInterfaceService.networkInterfaces.collect { interfaces ->
                latestInterfaces = interfaces
                actionChannel.send(interfaces)
            }
        }

        scope.launch {
            for (interfaces in actionChannel) {
                processNetworkChange(interfaces)
            }
        }
    }

    override fun setPairingV4Beacon(beacon: LocalPairingV4Beacon?) {
        val previous = activePairingV4Beacon
        if (previous == beacon) return
        activePairingV4Beacon = beacon
        actionChannel.trySend(latestInterfaces)
    }

    override fun refreshV4IdentityTxt() {
        actionChannel.trySend(latestInterfaces)
    }

    /**
     * RFC-004 §3.2.1 incremental JmDNS lifecycle:
     * NEVER calls full `closeServices()` when a single NIC flaps. Computes exact diff by
     * `hostAddress` — closing only removed IPs, adding only newly appeared IPs, and updating
     * TXT records in place only when the advertised TXT payload actually changed.
     */
    suspend fun processNetworkChange(interfaces: List<NetworkInterfaceInfo>) {
        val desiredByIp = interfaces.associateBy { it.hostAddress }
        val removedIps = jmdnsMap.keys.filter { it !in desiredByIp }

        if (removedIps.isNotEmpty()) {
            runCatching {
                withTimeout(CLOSE_TIMEOUT) {
                    coroutineScope {
                        removedIps
                            .map { ip ->
                                async {
                                    val jmDNS = jmdnsMap.remove(ip)
                                    registeredServiceInfoByIp.remove(ip)
                                    registeredTxtHashByIp.remove(ip)
                                    interfaceScanThrottle.remove(ip)
                                    deviceResolveThrottle.keys
                                        .filter { it.startsWith("${ip}_") }
                                        .forEach { deviceResolveThrottle.remove(it) }
                                    if (jmDNS != null) {
                                        runCatching {
                                            jmDNS.unregisterAllServices()
                                            jmDNS.close()
                                        }.onFailure { e ->
                                            logger.warn(e) { "Failed closing removed JmDNS for $ip" }
                                        }
                                    }
                                }
                            }.awaitAll()
                    }
                }
            }.onFailure { e ->
                logger.warn(e) { "Timed out closing removed JmDNS instances: $removedIps" }
            }
        }

        setup(interfaces)
    }

    suspend fun setup(interfaces: List<NetworkInterfaceInfo>) {
        if (interfaces.isEmpty()) return
        val hostInfoList = interfaces.map { info -> info.toHostInfo() }
        val endpointInfo = endpointInfoFactory.createEndpointInfo(hostInfoList)
        val syncInfo = SyncInfo(appInfo, endpointInfo)

        logger.debug { "Registering/updating mDNS service incrementally: $syncInfo" }

        val txtRecordDict = buildTxtRecordDict(syncInfo)
        val txtHash = txtRecordDict.hashCode()

        coroutineScope {
            hostInfoList
                .map { hostInfo ->
                    async {
                        val hostAddress = hostInfo.hostAddress
                        val existing = jmdnsMap[hostAddress]
                        if (existing == null) {
                            runCatching {
                                val jmDNS = JmDNS.create(InetAddress.getByName(hostAddress))
                                val serviceInfo =
                                    ServiceInfo.create(
                                        SERVICE_TYPE,
                                        "nemessixpaste@${appInfo.appInstanceId}@${hostAddress.replace(".", "_")}",
                                        endpointInfo.port,
                                        0,
                                        0,
                                        txtRecordDict,
                                    )
                                jmDNS.addServiceListener(SERVICE_TYPE, serviceListener)
                                jmDNS.registerService(serviceInfo)
                                jmdnsMap[hostAddress] = jmDNS
                                registeredServiceInfoByIp[hostAddress] = serviceInfo
                                registeredTxtHashByIp[hostAddress] = txtHash
                            }.onFailure { e ->
                                logger.warn(e) { "Failed to start incremental JmDNS on $hostAddress" }
                            }
                        } else if (registeredTxtHashByIp[hostAddress] != txtHash) {
                            runCatching {
                                val serviceInfo = registeredServiceInfoByIp[hostAddress]
                                if (serviceInfo != null) {
                                    serviceInfo.setText(txtRecordDict)
                                    registeredTxtHashByIp[hostAddress] = txtHash
                                }
                            }.onFailure { e ->
                                logger.warn(e) { "Failed updating TXT record on $hostAddress" }
                            }
                        }
                    }
                }.awaitAll()
        }
    }

    private fun buildTxtRecordDict(syncInfo: SyncInfo): Map<String, String> {
        val base = TxtRecordUtils.encodeToTxtRecordDict(syncInfo).toMutableMap()
        val beacon = activePairingV4Beacon
        val v4Id =
            beacon?.deviceId?.takeIf { it.isNotBlank() }
                ?: localV4DeviceIdProvider()?.takeIf { it.isNotBlank() }
        if (v4Id != null) {
            base[TXT_PAIRING_V4_ID] = v4Id
        }
        if (beacon != null) {
            base[TXT_PAIRING_V4_TAG] = beacon.p4Tag
            base[TXT_PAIRING_V4_DEV] = beacon.deviceName.take(48)
            base[TXT_PAIRING_V4_FP] = beacon.signPubFingerprint
        }
        return base
    }

    override fun refreshAll() {
        scope.launch {
            nearbyDeviceManager.startSearching()
            ensureMinExecutionTime(MIN_SEARCH_DURATION) {
                logger.info { "Manual refresh started..." }

                coroutineScope {
                    jmdnsMap
                        .map { (hostAddress, jmdns) ->
                            async {
                                // Force fresh multicast PTR queries by re-registering the listener.
                                // This resets JmDNS's internal state machine, triggering real
                                // network broadcasts instead of just searching the local cache.
                                jmdns.removeServiceListener(SERVICE_TYPE, serviceListener)
                                jmdns.addServiceListener(SERVICE_TYPE, serviceListener)

                                val services = jmdns.list(SERVICE_TYPE, ACTIVE_SCAN_TIMEOUT)
                                logger.debug { "Interface $hostAddress found ${services.size} services" }

                                services.forEach { serviceInfo ->
                                    jmdns.requestServiceInfo(SERVICE_TYPE, serviceInfo.name)
                                }
                            }
                        }.awaitAll()
                }
            }.onFailure { e ->
                logger.error(e) { "Error during manual refreshAll" }
            }
            nearbyDeviceManager.stopSearching()
            logger.info { "Manual refresh completed." }
        }
    }

    override fun refreshTarget(
        appInstanceId: String,
        hostInfoList: List<HostInfo>,
    ) {
        // Use the existing scope to avoid blocking the caller
        scope.launch {
            val currentTime = dateUtils.nowEpochMilliseconds()

            // Run scans in parallel across all interfaces
            jmdnsMap
                .map { (hostAddress, jmdns) ->
                    async {
                        refreshTargetOnInterface(hostAddress, jmdns, appInstanceId, currentTime)
                    }
                }.awaitAll()
        }
    }

    private fun refreshTargetOnInterface(
        hostAddress: String,
        jmdns: JmDNS,
        appInstanceId: String,
        currentTime: Long,
    ) {
        val servicePrefix = "nemessixpaste@$appInstanceId@"

        // 1. Try to find from local cache first
        var targetService = jmdns.list(SERVICE_TYPE).find { it.name.startsWith(servicePrefix) }

        // 2. Atomic check for heavy scan (Interface-level)
        if (targetService == null) {
            var performedScan = false
            interfaceScanThrottle.compute(hostAddress) { _, lastTime ->
                if (lastTime == null || currentTime - lastTime > INTERFACE_SCAN_INTERVAL) {
                    performedScan = true
                    currentTime // Update with current time
                } else {
                    lastTime // Keep the old timestamp
                }
            }

            if (performedScan) {
                logger.info { "Performing active scan for $appInstanceId on $hostAddress" }
                // list(type, timeout) is blocking
                val freshServices = jmdns.list(SERVICE_TYPE, ACTIVE_SCAN_TIMEOUT)
                targetService = freshServices.find { it.name.startsWith(servicePrefix) }
            }
        }

        // 3. Atomic check for device resolution (Device-level)
        if (targetService != null) {
            val deviceKey = "${hostAddress}_$appInstanceId"
            var shouldResolve = false
            deviceResolveThrottle.compute(deviceKey) { _, lastTime ->
                if (lastTime == null || currentTime - lastTime > DEVICE_RESOLVE_INTERVAL) {
                    shouldResolve = true
                    currentTime
                } else {
                    lastTime
                }
            }

            if (shouldResolve) {
                logger.info { "Requesting service info for $appInstanceId via $hostAddress" }
                jmdns.requestServiceInfo(SERVICE_TYPE, targetService.name)
            }
        }
    }

    /**
     * Suspending teardown of all registered jmDNS instances. Used on the network-change
     * hot path ([processNetworkChange]) so a rebuild never blocks the consumer coroutine.
     * jmDNS unregister/close are themselves blocking calls. [withTimeout] bounds
     * cooperative work, but cannot interrupt a native/blocking jmDNS call; lifecycle
     * shutdown therefore also has a hard wait bound in [close].
     */
    private suspend fun closeServices() {
        runCatching {
            withTimeout(CLOSE_TIMEOUT) {
                coroutineScope {
                    jmdnsMap.values
                        .map { jmDNS ->
                            async {
                                jmDNS.unregisterAllServices()
                                jmDNS.close()
                            }
                        }.awaitAll()
                }
            }
            jmdnsMap.clear()
            registeredServiceInfoByIp.clear()
            registeredTxtHashByIp.clear()
            interfaceScanThrottle.clear()
            deviceResolveThrottle.clear()
        }.onFailure { e ->
            logger.warn(e) { "Error closing Bonjour service" }
        }
    }

    /**
     * Lifecycle teardown (interface contract). The cleanup job is deliberately detached
     * from the synchronous caller: jmDNS scans and close calls may ignore coroutine
     * cancellation, so application shutdown waits at most [LIFECYCLE_CLOSE_TIMEOUT] and
     * then proceeds while the daemon-backed IO cleanup is allowed to finish.
     */
    override fun close() {
        val cleanupScope = CoroutineScope(ioDispatcher + SupervisorJob())
        val cleanupJob =
            cleanupScope.launch {
                scope.coroutineContext.job.cancelAndJoin()
                closeServices()
            }
        cleanupJob.invokeOnCompletion { cleanupScope.cancel() }

        runBlocking {
            val completed =
                withTimeoutOrNull(LIFECYCLE_CLOSE_TIMEOUT) {
                    cleanupJob.join()
                    true
                } ?: false
            if (!completed) {
                logger.warn {
                    "Bonjour lifecycle cleanup exceeded ${LIFECYCLE_CLOSE_TIMEOUT}ms; continuing shutdown"
                }
            }
        }
    }
}

class DesktopServiceListener(
    private val nearbyDeviceManager: NearbyDeviceManager,
    private val pairingV4BeaconRegistry: MdnsPairingV4BeaconRegistry? = null,
    private val localV4DeviceIdProvider: () -> String? = { null },
) : ServiceListener {

    private val logger = KotlinLogging.logger {}

    override fun serviceAdded(event: ServiceEvent) {
        logger.debug { "Service added: " + event.info }
    }

    override fun serviceRemoved(event: ServiceEvent) {
        runCatching {
            val serviceName = event.info.name
            if (serviceName.startsWith("nemessixpaste@")) {
                logger.debug { "Processing incremental service removed: $serviceName" }
                serviceName.split("@").takeIf { it.size == 3 }?.let { parts ->
                    val appInstanceId = parts[1]
                    val removedIp = parseRemovedHostFromServiceName(parts[2])
                    if (removedIp.isBlank()) return@let
                    // RFC-004 §3.2.1: Remove ONLY the withdrawn IP, never wipe the entire peer.
                    nearbyDeviceManager.removeDeviceAddress(appInstanceId, removedIp)
                    val v4Id =
                        event.info.textBytes
                            ?.takeIf { it.isNotEmpty() }
                            ?.let { bytes ->
                                val map: MutableMap<String, ByteArray> = mutableMapOf()
                                ByteWrangler.readProperties(map, bytes)
                                map[DesktopPasteBonjourService.TXT_PAIRING_V4_ID]?.decodeToString()?.trim()
                            }?.takeIf { it.isNotBlank() }
                            ?: pairingV4BeaconRegistry?.appInstanceV4Ids?.value?.get(appInstanceId)
                    if (!v4Id.isNullOrBlank()) {
                        pairingV4BeaconRegistry?.removeEndpoint(v4Id, removedIp)
                    }
                }
            }
        }.onFailure { e ->
            logger.debug(e) { "Failed to decode service removed event: ${event.info}" }
        }
    }

    override fun serviceResolved(event: ServiceEvent) {
        val textBytes = event.info.textBytes
        if (textBytes == null || textBytes.isEmpty()) {
            logger.debug { "Service resolved with empty textBytes: ${event.info.name}" }
            return
        }
        runCatching {
            val map: Map<String, ByteArray> = mutableMapOf()
            ByteWrangler.readProperties(map, textBytes)
            val syncInfo = TxtRecordUtils.decodeFromTxtRecordDict<SyncInfo>(map)
            nearbyDeviceManager.addDevice(syncInfo)

            val p4Tag = map[DesktopPasteBonjourService.TXT_PAIRING_V4_TAG]?.decodeToString()?.trim()
            val v4Id = map[DesktopPasteBonjourService.TXT_PAIRING_V4_ID]?.decodeToString()?.trim()
            val v4Fp = map[DesktopPasteBonjourService.TXT_PAIRING_V4_FP]?.decodeToString()?.trim().orEmpty()
            val v4Dev =
                map[DesktopPasteBonjourService.TXT_PAIRING_V4_DEV]?.decodeToString()?.trim()
                    ?: syncInfo.endpointInfo.deviceName
            val port = event.info.port.takeIf { it > 0 } ?: syncInfo.endpointInfo.port
            val inet4Addresses = event.info.inet4Addresses.orEmpty()
            val inet6Addresses = event.info.inet6Addresses.orEmpty()
            val rawResolvedHost =
                inet4Addresses.firstOrNull()?.hostAddress
                    ?: inet6Addresses.firstOrNull { !it.isLinkLocalAddress }?.hostAddress
                    ?: inet6Addresses.firstOrNull()?.hostAddress
                    ?: syncInfo.endpointInfo.hostInfoList
                        .firstOrNull()
                        ?.hostAddress
            val resolvedHost = rawResolvedHost?.let(::normalizeMdnsHostAddress)?.takeIf { it.isNotEmpty() }
            if (!v4Id.isNullOrBlank()) {
                pairingV4BeaconRegistry?.recordAppInstanceV4Mapping(syncInfo.appInfo.appInstanceId, v4Id)
                if (port > 0) {
                    val allHosts =
                        buildList {
                            inet4Addresses.mapNotNullTo(this) { it.hostAddress }
                            inet6Addresses.mapNotNullTo(this) { it.hostAddress }
                            syncInfo.endpointInfo.hostInfoList.mapTo(this) { it.hostAddress }
                        }.map(::normalizeMdnsHostAddress)
                            .filter { it.isNotEmpty() }
                            .distinct()
                    allHosts.forEach { host ->
                        pairingV4BeaconRegistry?.recordKnownPeerEndpoint(v4Id, formatHostPort(host, port))
                    }
                }
                if (!resolvedHost.isNullOrBlank() && port > 0) {
                    val endpoint = formatHostPort(resolvedHost, port)
                    if (!p4Tag.isNullOrBlank()) {
                        pairingV4BeaconRegistry?.upsertBeacon(
                            p4Tag = p4Tag,
                            deviceName = v4Dev,
                            deviceId = v4Id,
                            signPubFingerprint = v4Fp,
                            endpoint = endpoint,
                            port = port,
                            localDeviceId = localV4DeviceIdProvider(),
                        )
                    } else {
                        pairingV4BeaconRegistry?.clearBeaconByDeviceId(v4Id)
                        if (v4Id != localV4DeviceIdProvider()) {
                            pairingV4BeaconRegistry?.emitPeerEndpoint(v4Id, endpoint, removed = false)
                        }
                    }
                }
            }
        }.onFailure { e ->
            logger.debug(e) { "Failed to decode service resolved event: ${event.info}" }
        }
    }
}

private val IPV6_HEX_GROUP_REGEX = Regex("^[0-9a-fA-F]{1,4}$")

internal fun normalizeMdnsHostAddress(rawHost: String): String =
    rawHost
        .trim()
        .removeSurrounding("[", "]")
        .substringBefore('%')
        .trim()

internal fun parseRemovedHostFromServiceName(rawEncodedHost: String): String {
    val cleaned = normalizeMdnsHostAddress(rawEncodedHost)
    if (cleaned.isEmpty()) return ""
    if (isUnderscoredIpv4(cleaned)) {
        return cleaned.replace('_', '.')
    }
    if (cleaned.contains(':')) {
        val lastColon = cleaned.lastIndexOf(':')
        val tail = cleaned.substring(lastColon + 1)
        return if (isUnderscoredIpv4(tail)) {
            cleaned.substring(0, lastColon + 1) + tail.replace('_', '.')
        } else {
            cleaned
        }
    }
    if (isUnderscoredIpv6(cleaned)) {
        return cleaned.replace('_', ':')
    }
    return cleaned
}

private fun isUnderscoredIpv4(value: String): Boolean {
    val parts = value.split('_')
    if (parts.size != 4) return false
    return parts.all { part ->
        part.isNotEmpty() && part.length <= 3 && part.all(Char::isDigit) && part.toInt() in 0..255
    }
}

private fun isUnderscoredIpv6(value: String): Boolean {
    if (!value.contains('_') || value.contains(':')) return false
    val candidate = value.replace('_', ':')
    if (candidate.contains(":::")) return false
    if (candidate.startsWith(':') && !candidate.startsWith("::")) return false
    if (candidate.endsWith(':') && !candidate.endsWith("::")) return false
    val doubleColonCount = candidate.windowed(2).count { it == "::" }
    if (doubleColonCount > 1) return false
    val segments = candidate.split(':')
    if (doubleColonCount == 0) {
        return segments.size == 8 && segments.all { IPV6_HEX_GROUP_REGEX.matches(it) }
    }
    val nonEmpty = segments.filter { it.isNotEmpty() }
    return nonEmpty.size <= 7 && nonEmpty.all { IPV6_HEX_GROUP_REGEX.matches(it) }
}
