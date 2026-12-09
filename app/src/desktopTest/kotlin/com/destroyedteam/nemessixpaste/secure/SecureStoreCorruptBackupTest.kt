package com.destroyedteam.nemessixpaste.secure

import com.destroyedteam.nemessixpaste.app.AppFileType
import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.db.secure.SecureIO
import com.destroyedteam.nemessixpaste.path.AppPathProvider
import com.destroyedteam.nemessixpaste.platform.Platform
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toOkioPath
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import javax.crypto.AEADBadTagException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SecureStoreCorruptBackupTest {

    private lateinit var tempDir: Path

    @BeforeTest
    fun setUp() {
        SecureStorageStatusRegistry.clear()
        tempDir = Files.createTempDirectory("nemessix-f2-secure-test-")
    }

    @AfterTest
    fun tearDown() {
        SecureStorageStatusRegistry.clear()
        tempDir.toFile().deleteRecursively()
    }

    private fun testPathProvider(root: Path): AppPathProvider {
        val encryptDir = root.resolve("encrypt").also { Files.createDirectories(it) }
        return mockk<AppPathProvider>(relaxed = true) {
            every { resolve(any(), AppFileType.ENCRYPT) } answers {
                encryptDir.resolve(firstArg<String>()).toOkioPath()
            }
        }
    }

    private fun testPlatform(osName: String): Platform = Platform(osName, "x86_64", 64, "test")

    private fun testAppInfo(): AppInfo =
        AppInfo(
            appInstanceId = "f2-test-instance",
            userName = "testuser",
            appVersion = "0.3.0",
            appRevision = "1",
        )

    @Test
    fun `preserveCorruptSecureFile copies unreadable file to timestamped bak while keeping original sentinel`() {
        val original = File(tempDir.toFile(), "secure.data")
        val corruptBytes = byteArrayOf(0x00, 0x01, 0x7F, 0x42, 0x13)
        original.writeBytes(corruptBytes)

        val backup = preserveCorruptSecureFile(original, timestampMs = 1_770_000_123_456L)

        assertNotNull(backup)
        assertEquals("secure.data.corrupt.1770000123456.bak", backup.name)
        assertTrue(backup.exists(), "Corrupt backup must exist on disk")
        assertTrue(original.exists(), "Original corrupt sentinel must stay on disk across restarts until confirmed")
        assertContentEquals(corruptBytes, original.readBytes())
        assertContentEquals(corruptBytes, backup.readBytes())
    }

    @Test
    fun `DesktopSyncSecretBox seals and opens via Linux Secret Service when available`() =
        runTest {
            val keyring = mutableMapOf<String, String>()
            val box =
                DesktopSyncSecretBox(
                    appInfo = testAppInfo(),
                    appPathProvider = testPathProvider(tempDir),
                    platform = testPlatform(Platform.LINUX),
                    linuxGetPassword = { svc, acc -> keyring["$svc|$acc"] },
                    linuxSetPassword = { svc, acc, pwd ->
                        keyring["$svc|$acc"] = pwd
                        true
                    },
                )

            val secret = "syncgroup-v4-gsk-secret-material".encodeToByteArray()
            val sealed = box.seal(secret)
            assertFalse(sealed.contentEquals(secret))
            assertContentEquals(secret, box.open(sealed))
            val tampered =
                sealed.copyOf().also {
                    it[it.lastIndex] = (it.last().toInt() xor 0x01).toByte()
                }
            assertFailsWith<AEADBadTagException> { box.open(tampered) }
            assertEquals(1, keyring.size)
            assertEquals(SecureStorageMode.LINUX_SECRET_SERVICE, SecureStorageStatusRegistry.notice.value?.mode)
        }

    @Test
    fun `DesktopSyncSecretBox degrades explicitly to 0600 file on Linux when Secret Service is unavailable`() =
        runTest {
            val pathProvider = testPathProvider(tempDir)
            val box =
                DesktopSyncSecretBox(
                    appInfo = testAppInfo(),
                    appPathProvider = pathProvider,
                    platform = testPlatform(Platform.LINUX),
                    linuxGetPassword = { _, _ -> null },
                    linuxSetPassword = { _, _, _ -> false },
                )

            val secret = "fallback-0600-payload".encodeToByteArray()
            val sealed = box.seal(secret)
            assertContentEquals(secret, box.open(sealed))

            val keyFile = pathProvider.resolve("syncgroup-v4.key", AppFileType.ENCRYPT).toFile()
            assertTrue(keyFile.exists())
            assertEquals(SecureStorageMode.LINUX_FILE_0600_FALLBACK, SecureStorageStatusRegistry.notice.value?.mode)
            if (keyFile
                    .toPath()
                    .fileSystem
                    .supportedFileAttributeViews()
                    .contains("posix")
            ) {
                assertEquals(
                    PosixFilePermissions.fromString("rw-------"),
                    Files.getPosixFilePermissions(keyFile.toPath()),
                )
            }
        }

    @Test
    fun `DesktopSyncSecretBox preserves corrupt fallback key file and reports recovery notice`() =
        runTest {
            val pathProvider = testPathProvider(tempDir)
            val keyFile = pathProvider.resolve("syncgroup-v4.key", AppFileType.ENCRYPT).toFile()
            val garbage = "not-valid-base64-aes-key!!!".encodeToByteArray()
            keyFile.writeBytes(garbage)

            val box =
                DesktopSyncSecretBox(
                    appInfo = testAppInfo(),
                    appPathProvider = pathProvider,
                    platform = testPlatform(Platform.LINUX),
                    linuxGetPassword = { _, _ -> null },
                    linuxSetPassword = { _, _, _ -> false },
                )

            val error =
                assertFailsWith<CorruptSecureStorageException> {
                    box.seal("fresh-payload".encodeToByteArray())
                }

            val notice = SecureStorageStatusRegistry.notice.value
            assertNotNull(notice)
            assertTrue(notice.requiresRecoveryPrompt)
            val backupPath = assertNotNull(notice.corruptBackupPath)
            assertEquals(backupPath, error.backupPath)
            val backupFile = File(backupPath)
            assertTrue(backupFile.exists(), "Corrupt key backup must be preserved on disk")
            assertContentEquals(garbage, backupFile.readBytes())

            box.resetCorruptKeyAfterUserConfirmation()
            assertFalse(SecureStorageStatusRegistry.notice.value?.requiresRecoveryPrompt == true)
            val sealed = box.seal("fresh-payload".encodeToByteArray())
            assertContentEquals("fresh-payload".encodeToByteArray(), box.open(sealed))
        }

    @Test
    fun `LinuxSecureStoreFactory preserves corrupt secure data instead of deleting`() {
        val pathProvider = testPathProvider(tempDir)
        val secureFile = pathProvider.resolve("secure.data", AppFileType.ENCRYPT).toFile()
        val corruptBytes = "corrupted-secure-store-blob".encodeToByteArray()
        secureFile.writeBytes(corruptBytes)
        var secretServiceWrites = 0

        val serializer =
            mockk<SecureKeyPairSerializer>(relaxed = true) {
                io.mockk.coEvery { decodeSecureKeyPair(any()) } throws IllegalArgumentException("corrupt secure.data")
                io.mockk.coEvery { encodeSecureKeyPair(any()) } returns byteArrayOf(1, 2, 3, 4)
            }
        val factory =
            LinuxSecureStoreFactory(
                appPathProvider = pathProvider,
                secureKeyPairSerializer = serializer,
                secureIO = mockk<SecureIO>(relaxed = true),
                secretServiceGet = { _, _ -> null },
                secretServiceSet = { _, _, _ ->
                    secretServiceWrites += 1
                    true
                },
            )
        val store = factory.createSecureStore()
        assertNotNull(store)
        assertNotNull(store.secureKeyPair)
        assertEquals(0, secretServiceWrites, "Corrupt storage must never overwrite Secret Service")
        assertTrue(secureFile.exists(), "Original corrupt sentinel must remain on disk until user confirms")
        assertContentEquals(corruptBytes, secureFile.readBytes())

        // A second restart before user confirmation must STILL remain in read-only recovery mode (zero writes)
        val secondRestartStore = factory.createSecureStore()
        assertNotNull(secondRestartStore.secureKeyPair)
        assertEquals(0, secretServiceWrites, "Second restart before confirmation must still perform zero writes")
        assertContentEquals(corruptBytes, secureFile.readBytes())

        val notice = SecureStorageStatusRegistry.notice.value
        assertNotNull(notice)
        assertTrue(notice.requiresRecoveryPrompt)
        val backupPath = assertNotNull(notice.corruptBackupPath)
        val backupFile = File(backupPath)
        assertTrue(backupFile.exists(), "Corrupt secure.data must be preserved as .bak")
        assertContentEquals(corruptBytes, backupFile.readBytes())

        val resetStore = factory.resetCorruptStoreAfterUserConfirmation()
        assertNotNull(resetStore.secureKeyPair)
        assertEquals(1, secretServiceWrites, "Confirmed reset should create a fresh Secret Service key")
        assertTrue(secureFile.exists(), "Confirmed reset should persist a fresh secure.data")
        assertFalse(SecureStorageStatusRegistry.notice.value?.requiresRecoveryPrompt == true)
    }

    @Test
    fun `Linux Secret Service namespace is isolated by secure data directory`() {
        val serviceNames = mutableListOf<String>()
        val serializer =
            mockk<SecureKeyPairSerializer>(relaxed = true) {
                io.mockk.coEvery { encodeSecureKeyPair(any()) } returns byteArrayOf(1, 2, 3)
            }
        val secureIO = mockk<SecureIO>(relaxed = true)
        val firstRoot = Files.createTempDirectory(tempDir, "profile-a-")
        val secondRoot = Files.createTempDirectory(tempDir, "profile-b-")

        LinuxSecureStoreFactory(
            appPathProvider = testPathProvider(firstRoot),
            secureKeyPairSerializer = serializer,
            secureIO = secureIO,
            secretServiceGet = { service, _ ->
                serviceNames += service
                null
            },
            secretServiceSet = { _, _, _ -> false },
        ).createSecureStore()
        LinuxSecureStoreFactory(
            appPathProvider = testPathProvider(secondRoot),
            secureKeyPairSerializer = serializer,
            secureIO = secureIO,
            secretServiceGet = { service, _ ->
                serviceNames += service
                null
            },
            secretServiceSet = { _, _, _ -> false },
        ).createSecureStore()

        assertEquals(2, serviceNames.size)
        assertNotEquals(serviceNames[0], serviceNames[1])
    }

    @Test
    fun `MacosSecureStoreFactory reports malformed keychain credential without crashing`() {
        var keychainWrites = 0
        val serializer =
            mockk<SecureKeyPairSerializer>(relaxed = true) {
                io.mockk.coEvery { encodeSecureKeyPair(any()) } returns byteArrayOf(9, 8, 7)
            }
        val factory =
            MacosSecureStoreFactory(
                appInfo = testAppInfo(),
                appPathProvider = testPathProvider(tempDir),
                secureKeyPairSerializer = serializer,
                secureIO = mockk<SecureIO>(relaxed = true),
                macosGetPassword = { _, _ -> "malformed-keychain-value" },
                macosSetPassword = { _, _, _ ->
                    keychainWrites += 1
                    true
                },
            )

        val store = factory.createSecureStore()
        assertNotNull(store)
        assertNotNull(store.secureKeyPair)
        assertEquals(0, keychainWrites, "Corrupt storage must never overwrite the Keychain")
        assertFalse(
            testPathProvider(tempDir).resolve("secure.data", AppFileType.ENCRYPT).toFile().exists(),
            "Corrupt storage must not silently create secure.data",
        )
        val notice = assertNotNull(SecureStorageStatusRegistry.notice.value)
        assertTrue(notice.requiresRecoveryPrompt)
        assertEquals(SecureStorageMode.OS_KEYCHAIN, notice.mode)
        assertEquals("macOS Keychain credential malformed; recovery required", notice.detail)

        val resetStore = factory.resetCorruptStoreAfterUserConfirmation()
        assertNotNull(resetStore.secureKeyPair)
        assertEquals(1, keychainWrites, "Confirmed reset should create a fresh Keychain credential")
        assertTrue(
            testPathProvider(tempDir).resolve("secure.data", AppFileType.ENCRYPT).toFile().exists(),
            "Confirmed reset should persist a fresh secure.data",
        )
        assertFalse(SecureStorageStatusRegistry.notice.value?.requiresRecoveryPrompt == true)
    }

    private fun fakeDpapiEncrypt(plain: ByteArray): ByteArray =
        DPAPI_TEST_PREFIX + plain.map { (it.toInt() xor 0x5A).toByte() }.toByteArray()

    private fun fakeDpapiDecrypt(cipher: ByteArray): ByteArray? {
        if (cipher.size < DPAPI_TEST_PREFIX.size ||
            !cipher.copyOfRange(0, DPAPI_TEST_PREFIX.size).contentEquals(DPAPI_TEST_PREFIX)
        ) {
            return null
        }
        return cipher
            .copyOfRange(DPAPI_TEST_PREFIX.size, cipher.size)
            .map { (it.toInt() xor 0x5A).toByte() }
            .toByteArray()
    }

    @Test
    fun `WindowsSecureStoreFactory preserves corrupt file when decrypt returns null and resets on confirmation`() {
        val pathProvider = testPathProvider(tempDir)
        val secureFile = pathProvider.resolve("secure.data", AppFileType.ENCRYPT).toFile()
        val corruptBytes = "corrupted-windows-dpapi-blob".encodeToByteArray()
        secureFile.writeBytes(corruptBytes)
        var encryptWrites = 0
        val serializer = SecureKeyPairSerializer()

        val factory =
            WindowsSecureStoreFactory(
                appPathProvider = pathProvider,
                secureKeyPairSerializer = serializer,
                secureIO = mockk<SecureIO>(relaxed = true),
                encryptData = { plain ->
                    encryptWrites += 1
                    fakeDpapiEncrypt(plain)
                },
                decryptData = ::fakeDpapiDecrypt,
            )

        val recoveryStore = factory.createSecureStore()
        assertNotNull(recoveryStore)
        assertNotNull(recoveryStore.secureKeyPair)
        val ephemeralPublicKey =
            runBlocking {
                serializer.encodeSignPublicKey(recoveryStore.secureKeyPair.signKeyPair.publicKey)
            }
        assertTrue(ephemeralPublicKey.isNotEmpty(), "Ephemeral recovery store must be usable in memory")
        assertEquals(0, encryptWrites, "Corrupt Windows store must never call DPAPI encrypt")
        assertTrue(secureFile.exists(), "Original corrupt sentinel must remain on disk until user confirms")
        assertContentEquals(corruptBytes, secureFile.readBytes())

        // Second restart before user confirmation MUST remain in read-only recovery mode (zero writes)
        val secondRestartStore = factory.createSecureStore()
        assertNotNull(secondRestartStore.secureKeyPair)
        assertEquals(0, encryptWrites, "Second restart before confirmation must still perform zero DPAPI writes")
        assertContentEquals(corruptBytes, secureFile.readBytes())

        val notice = assertNotNull(SecureStorageStatusRegistry.notice.value)
        assertEquals(SecureStorageMode.WINDOWS_DPAPI, notice.mode)
        assertTrue(notice.requiresRecoveryPrompt)
        val backupPath = assertNotNull(notice.corruptBackupPath)
        val backupFile = File(backupPath)
        assertTrue(backupFile.exists(), "Corrupt secure.data must be preserved as .bak")
        assertTrue(backupFile.name.startsWith("secure.data.corrupt.") && backupFile.name.endsWith(".bak"))
        assertContentEquals(corruptBytes, backupFile.readBytes())

        val resetStore = factory.resetCorruptStoreAfterUserConfirmation()
        assertNotNull(resetStore.secureKeyPair)
        assertEquals(1, encryptWrites, "Confirmed reset should encrypt and persist once")
        assertTrue(secureFile.exists(), "Confirmed reset should persist a fresh secure.data")
        assertTrue(
            secureFile.readBytes().copyOfRange(0, DPAPI_TEST_PREFIX.size).contentEquals(DPAPI_TEST_PREFIX),
            "Persisted secure.data must be encrypted with DPAPI",
        )
        val resetNotice = assertNotNull(SecureStorageStatusRegistry.notice.value)
        assertEquals(SecureStorageMode.WINDOWS_DPAPI, resetNotice.mode)
        assertFalse(resetNotice.requiresRecoveryPrompt)
        assertNull(resetNotice.corruptBackupPath)

        val reloadedStore = factory.createSecureStore()
        assertEquals(1, encryptWrites, "Reloading persisted store must not rewrite secure.data")
        val reloadedNotice = assertNotNull(SecureStorageStatusRegistry.notice.value)
        assertEquals(SecureStorageMode.WINDOWS_DPAPI, reloadedNotice.mode)
        assertFalse(reloadedNotice.requiresRecoveryPrompt)
        assertNull(reloadedNotice.corruptBackupPath)
        runBlocking {
            assertContentEquals(
                serializer.encodeSignPublicKey(resetStore.secureKeyPair.signKeyPair.publicKey),
                serializer.encodeSignPublicKey(reloadedStore.secureKeyPair.signKeyPair.publicKey),
                "Subsequent createSecureStore() should load the persisted keypair cleanly",
            )
        }
    }

    @Test
    fun `WindowsSecureStoreFactory preserves corrupt secure data when decrypt throws`() {
        val pathProvider = testPathProvider(tempDir)
        val secureFile = pathProvider.resolve("secure.data", AppFileType.ENCRYPT).toFile()
        val corruptBytes = "dpapi-throwing-payload".encodeToByteArray()
        secureFile.writeBytes(corruptBytes)
        var encryptWrites = 0
        val serializer = SecureKeyPairSerializer()

        val factory =
            WindowsSecureStoreFactory(
                appPathProvider = pathProvider,
                secureKeyPairSerializer = serializer,
                secureIO = mockk<SecureIO>(relaxed = true),
                encryptData = { plain ->
                    encryptWrites += 1
                    fakeDpapiEncrypt(plain)
                },
                decryptData = { throw IllegalStateException("Simulated DPAPI CryptUnprotectData failure") },
            )

        val recoveryStore = factory.createSecureStore()
        assertNotNull(recoveryStore)
        assertNotNull(recoveryStore.secureKeyPair)
        val ephemeralPublicKey =
            runBlocking {
                serializer.encodeSignPublicKey(recoveryStore.secureKeyPair.signKeyPair.publicKey)
            }
        assertTrue(ephemeralPublicKey.isNotEmpty(), "Ephemeral recovery store must be usable in memory")
        assertEquals(0, encryptWrites, "Corrupt Windows store must never call DPAPI encrypt")
        assertTrue(secureFile.exists(), "Original corrupt sentinel must remain untouched on disk")
        assertContentEquals(corruptBytes, secureFile.readBytes())

        val notice = assertNotNull(SecureStorageStatusRegistry.notice.value)
        assertEquals(SecureStorageMode.WINDOWS_DPAPI, notice.mode)
        assertTrue(notice.requiresRecoveryPrompt)
        val backupFile = File(assertNotNull(notice.corruptBackupPath))
        assertTrue(backupFile.exists(), "Corrupt secure.data must be preserved as .bak")
        assertTrue(backupFile.name.startsWith("secure.data.corrupt.") && backupFile.name.endsWith(".bak"))
        assertContentEquals(corruptBytes, backupFile.readBytes())
    }

    @Test
    fun `WindowsSecureStoreFactory preserves corrupt secure data when decoded keypair is invalid`() {
        val pathProvider = testPathProvider(tempDir)
        val secureFile = pathProvider.resolve("secure.data", AppFileType.ENCRYPT).toFile()
        val encryptedInvalidKeyPair = fakeDpapiEncrypt("not-a-valid-serialized-keypair".encodeToByteArray())
        secureFile.writeBytes(encryptedInvalidKeyPair)
        var encryptWrites = 0
        val serializer = SecureKeyPairSerializer()

        val factory =
            WindowsSecureStoreFactory(
                appPathProvider = pathProvider,
                secureKeyPairSerializer = serializer,
                secureIO = mockk<SecureIO>(relaxed = true),
                encryptData = { plain ->
                    encryptWrites += 1
                    fakeDpapiEncrypt(plain)
                },
                decryptData = ::fakeDpapiDecrypt,
            )

        val recoveryStore = factory.createSecureStore()
        assertNotNull(recoveryStore)
        assertNotNull(recoveryStore.secureKeyPair)
        val ephemeralPublicKey =
            runBlocking {
                serializer.encodeSignPublicKey(recoveryStore.secureKeyPair.signKeyPair.publicKey)
            }
        assertTrue(ephemeralPublicKey.isNotEmpty(), "Ephemeral recovery store must be usable in memory")
        assertEquals(0, encryptWrites, "Corrupt Windows store must never call DPAPI encrypt")
        assertTrue(secureFile.exists(), "Original corrupt sentinel must remain untouched on disk")
        assertContentEquals(encryptedInvalidKeyPair, secureFile.readBytes())

        val notice = assertNotNull(SecureStorageStatusRegistry.notice.value)
        assertEquals(SecureStorageMode.WINDOWS_DPAPI, notice.mode)
        assertTrue(notice.requiresRecoveryPrompt)
        val backupFile = File(assertNotNull(notice.corruptBackupPath))
        assertTrue(backupFile.exists(), "Corrupt secure.data must be preserved as .bak")
        assertTrue(backupFile.name.startsWith("secure.data.corrupt.") && backupFile.name.endsWith(".bak"))
        assertContentEquals(encryptedInvalidKeyPair, backupFile.readBytes())
    }

    @Test
    fun `WindowsSecureStoreFactory confirmed reset preserves existing file before overwriting`() {
        val pathProvider = testPathProvider(tempDir)
        val secureFile = pathProvider.resolve("secure.data", AppFileType.ENCRYPT).toFile()
        val originalCorruptBytes = "unmoved-corrupt-secure-data".encodeToByteArray()
        secureFile.writeBytes(originalCorruptBytes)
        var encryptWrites = 0
        val serializer = SecureKeyPairSerializer()

        val factory =
            WindowsSecureStoreFactory(
                appPathProvider = pathProvider,
                secureKeyPairSerializer = serializer,
                secureIO = mockk<SecureIO>(relaxed = true),
                encryptData = { plain ->
                    encryptWrites += 1
                    fakeDpapiEncrypt(plain)
                },
                decryptData = ::fakeDpapiDecrypt,
            )

        val resetStore = factory.resetCorruptStoreAfterUserConfirmation()
        assertEquals(1, encryptWrites)
        assertTrue(secureFile.exists())
        val backups =
            secureFile.parentFile
                .listFiles { _, name -> name.startsWith("secure.data.corrupt.") && name.endsWith(".bak") }
                .orEmpty()
        assertEquals(1, backups.size, "Existing secure.data must be preserved before confirmed reset overwrites it")
        assertContentEquals(originalCorruptBytes, backups.single().readBytes())

        val reloadedStore = factory.createSecureStore()
        assertEquals(1, encryptWrites)
        assertFalse(SecureStorageStatusRegistry.notice.value?.requiresRecoveryPrompt == true)
        runBlocking {
            assertContentEquals(
                serializer.encodeSignPublicKey(resetStore.secureKeyPair.signKeyPair.publicKey),
                serializer.encodeSignPublicKey(reloadedStore.secureKeyPair.signKeyPair.publicKey),
            )
        }
    }

    private companion object {
        val DPAPI_TEST_PREFIX =
            byteArrayOf('D'.code.toByte(), 'P'.code.toByte(), 'A'.code.toByte(), 'P'.code.toByte())
    }
}
