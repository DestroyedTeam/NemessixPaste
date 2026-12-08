//! Local multi-channel route preference classification, per-endpoint circuit breaker,
//! single-winner Happy-Eyeballs probe planner, and single-owner make-before-break
//! `channelGeneration` arbitration (RFC-004 v2.1 §3.1 & §3.2).

use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddrV4};

/// Timeout (ms) for draining in-flight responses on an old primary channel slot.
pub const DRAIN_TIMEOUT_MS: u64 = 2_000;
/// Minimum dwell time (ms) on the current primary channel before promoting to a higher tier
/// (unless bypassed by an OS network-change event).
pub const DWELL_HYSTERESIS_MS: u64 = 15_000;
/// Consecutive successful probes required before promoting a higher-tier candidate.
pub const REQUIRED_CONSECUTIVE_PROBES: u32 = 2;

/// HTTP-equivalent status code returned for stale `channelGeneration` frames.
pub const STALE_CHANNEL_GEN_STATUS: u16 = 409;
/// Stable protocol error code returned for stale `channelGeneration` frames.
pub const STALE_CHANNEL_GEN_CODE: &str = "L1_STALE_CHANNEL_GEN";

/// Happy-Eyeballs stagger delay (ms) for Tier 1A / Tier 1B local routes.
pub const TIER1_STAGGER_DELAY_MS: u64 = 0;
/// Happy-Eyeballs stagger delay (ms) for Tier 2 tunnel / routed overlay candidates.
pub const TIER2_STAGGER_DELAY_MS: u64 = 350;
/// Happy-Eyeballs stagger delay (ms) for Tier 3 optional WAN blind relay candidates.
pub const TIER3_STAGGER_DELAY_MS: u64 = 1_200;

/// Locally classified route preference tier (RFC-004 v2.1 §3.1).
///
/// Variant ordering matches ascending priority weight so `Tier1A > Tier1B > Tier2 > Tier3 > Excluded`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Serialize, Deserialize)]
#[repr(u8)]
pub enum RouteTier {
    /// Tier 0 blacklist: unroutable, Fake-IP, loopback, cellular, disabled relay, etc.
    Excluded = 0,
    /// Optional WAN blind relay (only enabled when `enable_wan_relay == true`).
    Tier3 = 20,
    /// Tunnel (`utun*`, `tailscale*`, `wg*`, `zt*`, `tun*`, `wintun*`) or gateway-routed private/overlay.
    Tier2 = 60,
    /// On-link Wi-Fi (or other on-link private/ULA interface).
    Tier1B = 100,
    /// On-link wired Ethernet or VM/Thunderbolt bridge (`bridge*`, `vmnet*`, `vethernet*`, `virbr*`).
    Tier1A = 110,
}

impl RouteTier {
    /// Exact numeric priority weight specified by RFC-004 v2.1 §3.1.
    pub const fn priority_weight(self) -> u8 {
        self as u8
    }

    /// TCP/transport connect timeout in milliseconds for this tier.
    pub const fn connect_timeout_ms(self) -> u64 {
        match self {
            Self::Tier1A | Self::Tier1B => 300,
            Self::Tier2 => 800,
            Self::Tier3 => 2_000,
            Self::Excluded => 0,
        }
    }

    /// End-to-end probe timeout in milliseconds for this tier.
    pub const fn probe_timeout_ms(self) -> u64 {
        match self {
            Self::Tier1A | Self::Tier1B => 600,
            Self::Tier2 => 1_500,
            Self::Tier3 => 4_000,
            Self::Excluded => 0,
        }
    }

    /// Happy-Eyeballs launch stagger delay in milliseconds for this tier.
    pub const fn stagger_delay_ms(self) -> u64 {
        match self {
            Self::Tier1A | Self::Tier1B => TIER1_STAGGER_DELAY_MS,
            Self::Tier2 => TIER2_STAGGER_DELAY_MS,
            Self::Tier3 => TIER3_STAGGER_DELAY_MS,
            Self::Excluded => u64::MAX,
        }
    }

    pub const fn is_excluded(self) -> bool {
        matches!(self, Self::Excluded)
    }
}

/// Locally observed network interface kind (never trusted from remote peer advertisements).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum InterfaceKind {
    WiredEthernet,
    VmOrThunderboltBridge,
    Wifi,
    Tunnel,
    ContainerIsolated,
    Cellular,
    ProprietaryUnroutable,
    Relay,
    Unknown,
}

/// Local route candidate evaluated exclusively from local OS networking metadata.
///
/// Intentionally omits any peer-reported tier or priority field so remote peers cannot
/// influence local route classification.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct LocalRouteCandidate {
    pub device_id: String,
    pub endpoint: String,
    pub ip: Option<IpAddr>,
    pub prefix_len: u8,
    pub interface_name: Option<String>,
    pub interface_kind: InterfaceKind,
    pub is_on_link: bool,
    pub enable_wan_relay: bool,
}

/// Returns `true` if the IPv4 address falls in an always-excluded range:
/// `0.0.0.0/8`, `127.0.0.0/8`, `198.18.0.0/15` (Fake-IP), multicast `224.0.0.0/4`,
/// reserved `240.0.0.0/4`, or broadcast `255.255.255.255`.
pub fn is_excluded_ipv4(ip: Ipv4Addr) -> bool {
    let [a, b, _, _] = ip.octets();
    // 0.0.0.0/8 (unspecified / "this network")
    if a == 0 {
        return true;
    }
    // 127.0.0.0/8 (loopback)
    if a == 127 {
        return true;
    }
    // 198.18.0.0/15 (RFC 2544 benchmark / Clash, Mihomo, Sing-box Fake-IP pool)
    if a == 198 && (b == 18 || b == 19) {
        return true;
    }
    // 224.0.0.0/4 (multicast) and 240.0.0.0/4 (reserved + 255.255.255.255 broadcast)
    if a >= 224 {
        return true;
    }
    false
}

/// Returns `true` if `ip` is in any always-excluded IPv4 or IPv6 range.
pub fn is_excluded_ip(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(v4) => is_excluded_ipv4(v4),
        IpAddr::V6(v6) => is_excluded_ipv6(v6),
    }
}

fn is_excluded_ipv6(v6: Ipv6Addr) -> bool {
    if v6.is_loopback() || v6.is_unspecified() || v6.is_multicast() {
        return true;
    }
    if let Some(mapped_v4) = v6.to_ipv4_mapped() {
        return is_excluded_ipv4(mapped_v4);
    }
    false
}

/// Validates whether an IPv4 address is a usable host IP within its subnet `prefix_len`.
///
/// Fixes RFC-004 F5 `.1` bug: for `prefix_len <= 30`, rejects ONLY the subnet network address
/// and subnet broadcast address, so valid VM/bridge host gateways such as `10.200.0.1/24`
/// and `192.168.64.1/24` are accepted. For `prefix_len == 31` (RFC 3021) or `32`, allows
/// any non-excluded IPv4 address.
pub fn is_valid_host_ipv4(ip: Ipv4Addr, prefix_len: u8) -> bool {
    if prefix_len > 32 || is_excluded_ipv4(ip) {
        return false;
    }
    if prefix_len == 31 || prefix_len == 32 {
        return true;
    }
    let mask: u32 = if prefix_len == 0 {
        0
    } else {
        !0u32 << (32 - prefix_len)
    };
    let ip_u32 = u32::from(ip);
    let network = ip_u32 & mask;
    let broadcast = network | !mask;
    ip_u32 != network && ip_u32 != broadcast
}

fn is_ipv4_cgnat(v4: Ipv4Addr) -> bool {
    let [a, b, _, _] = v4.octets();
    a == 100 && (b & 0xC0) == 64
}

fn is_ipv6_ula(v6: Ipv6Addr) -> bool {
    (v6.segments()[0] & 0xfe00) == 0xfc00
}

fn is_ipv6_unicast_link_local(v6: Ipv6Addr) -> bool {
    (v6.segments()[0] & 0xffc0) == 0xfe80
}

fn is_private_cgnat_or_ula(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(v4) => v4.is_private() || is_ipv4_cgnat(v4),
        IpAddr::V6(v6) => {
            if let Some(mapped) = v6.to_ipv4_mapped() {
                mapped.is_private() || is_ipv4_cgnat(mapped)
            } else {
                is_ipv6_ula(v6)
            }
        }
    }
}

fn is_on_link_private_or_local(ip: IpAddr) -> bool {
    if is_private_cgnat_or_ula(ip) {
        return true;
    }
    match ip {
        IpAddr::V4(v4) => v4.is_link_local(),
        IpAddr::V6(v6) => is_ipv6_unicast_link_local(v6),
    }
}

/// Classifies an OS interface name case-insensitively into a known `InterfaceKind`.
pub fn classify_interface_name(name: &str) -> Option<InterfaceKind> {
    let lower = name.trim().to_ascii_lowercase();
    if lower.is_empty() {
        return None;
    }
    if lower.starts_with("awdl") || lower.starts_with("llw") || lower.starts_with("anpi") {
        return Some(InterfaceKind::ProprietaryUnroutable);
    }
    if lower.starts_with("rmnet") || lower.starts_with("pdp_ip") {
        return Some(InterfaceKind::Cellular);
    }
    if lower.starts_with("bridge")
        || lower.starts_with("vmnet")
        || lower.starts_with("vethernet")
        || lower.starts_with("virbr")
    {
        return Some(InterfaceKind::VmOrThunderboltBridge);
    }
    if lower == "docker0" || lower.starts_with("veth") {
        return Some(InterfaceKind::ContainerIsolated);
    }
    if lower.starts_with("utun")
        || lower.starts_with("tailscale")
        || lower.starts_with("wg")
        || lower.starts_with("zt")
        || lower.starts_with("tun")
        || lower.starts_with("wintun")
    {
        return Some(InterfaceKind::Tunnel);
    }
    None
}

/// Classifies a local route candidate into a `RouteTier` using strictly local OS signals.
///
/// Peer-reported tiers are never accepted or trusted.
pub fn classify_local_candidate(info: &LocalRouteCandidate) -> RouteTier {
    let effective_kind = if info.interface_kind == InterfaceKind::Relay {
        InterfaceKind::Relay
    } else {
        info.interface_name
            .as_deref()
            .and_then(classify_interface_name)
            .unwrap_or(info.interface_kind)
    };

    if effective_kind == InterfaceKind::Relay {
        if !info.enable_wan_relay {
            return RouteTier::Excluded;
        }
        if let Some(ip) = info.ip {
            if is_excluded_ip(ip) {
                return RouteTier::Excluded;
            }
        }
        return RouteTier::Tier3;
    }

    let Some(ip) = info.ip else {
        return RouteTier::Excluded;
    };

    if is_excluded_ip(ip) {
        return RouteTier::Excluded;
    }
    if let IpAddr::V4(v4) = ip {
        if !is_valid_host_ipv4(v4, info.prefix_len) {
            return RouteTier::Excluded;
        }
    }

    match effective_kind {
        InterfaceKind::ProprietaryUnroutable | InterfaceKind::Cellular => RouteTier::Excluded,
        InterfaceKind::ContainerIsolated if !info.is_on_link => RouteTier::Excluded,
        _ if info.is_on_link => match effective_kind {
            InterfaceKind::WiredEthernet | InterfaceKind::VmOrThunderboltBridge => {
                RouteTier::Tier1A
            }
            InterfaceKind::Wifi => RouteTier::Tier1B,
            InterfaceKind::Tunnel => RouteTier::Tier2,
            InterfaceKind::ContainerIsolated | InterfaceKind::Unknown => {
                if is_on_link_private_or_local(ip) {
                    RouteTier::Tier1B
                } else {
                    RouteTier::Excluded
                }
            }
            InterfaceKind::Relay
            | InterfaceKind::Cellular
            | InterfaceKind::ProprietaryUnroutable => RouteTier::Excluded,
        },
        _ => match effective_kind {
            InterfaceKind::Tunnel => RouteTier::Tier2,
            _ if is_private_cgnat_or_ula(ip) => RouteTier::Tier2,
            _ => RouteTier::Excluded,
        },
    }
}

/// Exponential backoff quarantine schedule for per-endpoint probe/connect failures.
pub const fn backoff_duration_ms(consecutive_failures: u32) -> u64 {
    match consecutive_failures {
        0 | 1 => 0,
        2 => 10_000,
        3 => 30_000,
        4 => 120_000,
        _ => 300_000,
    }
}

/// Health and quarantine tracking record for a single `(device_id, endpoint)` pair.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
pub struct EndpointCircuitState {
    pub ewma_rtt_ms: Option<f64>,
    pub consecutive_failures: u32,
    pub quarantine_until_ms: u64,
    pub last_seen_ms: u64,
}

/// Per-endpoint exponential backoff circuit breaker keyed by `(device_id, endpoint)`.
#[derive(Debug, Clone, Default)]
pub struct EndpointCircuitBreaker {
    entries: BTreeMap<(String, String), EndpointCircuitState>,
}

impl EndpointCircuitBreaker {
    pub fn new() -> Self {
        Self::default()
    }

    /// Record a successful probe/connect: resets failure count & quarantine and updates EWMA RTT
    /// using `0.3 * rtt_ms + 0.7 * prev`.
    pub fn record_success(&mut self, device_id: &str, endpoint: &str, rtt_ms: f64, now_ms: u64) {
        let sanitized_rtt = if rtt_ms.is_finite() && rtt_ms >= 0.0 {
            rtt_ms
        } else {
            0.0
        };
        let entry = self
            .entries
            .entry((device_id.to_string(), endpoint.to_string()))
            .or_default();
        entry.consecutive_failures = 0;
        entry.quarantine_until_ms = 0;
        entry.last_seen_ms = now_ms;
        entry.ewma_rtt_ms = Some(match entry.ewma_rtt_ms {
            Some(prev) => 0.3 * sanitized_rtt + 0.7 * prev,
            None => sanitized_rtt,
        });
    }

    /// Record a failed probe/connect: increments `consecutive_failures` and applies exponential
    /// backoff quarantine starting at `consecutive_failures >= 2`.
    pub fn record_failure(&mut self, device_id: &str, endpoint: &str, now_ms: u64) {
        let entry = self
            .entries
            .entry((device_id.to_string(), endpoint.to_string()))
            .or_default();
        entry.consecutive_failures = entry.consecutive_failures.saturating_add(1);
        entry.last_seen_ms = now_ms;
        let backoff = backoff_duration_ms(entry.consecutive_failures);
        if backoff > 0 {
            entry.quarantine_until_ms = now_ms.saturating_add(backoff);
        }
    }

    /// Returns `true` if `(device_id, endpoint)` is currently quarantined at `now_ms`.
    pub fn is_quarantined(&self, device_id: &str, endpoint: &str, now_ms: u64) -> bool {
        self.entries
            .get(&(device_id.to_string(), endpoint.to_string()))
            .is_some_and(|e| e.quarantine_until_ms > now_ms)
    }

    /// Returns the smoothed EWMA RTT (ms) for `(device_id, endpoint)`, if measured.
    pub fn ewma_rtt_ms(&self, device_id: &str, endpoint: &str) -> Option<f64> {
        self.entries
            .get(&(device_id.to_string(), endpoint.to_string()))
            .and_then(|e| e.ewma_rtt_ms)
    }

    /// Returns the full circuit state for `(device_id, endpoint)`, if tracked.
    pub fn state(&self, device_id: &str, endpoint: &str) -> Option<&EndpointCircuitState> {
        self.entries
            .get(&(device_id.to_string(), endpoint.to_string()))
    }

    /// Clears quarantine for a specific `(device_id, endpoint)` (e.g. on fresh mDNS record).
    pub fn clear_quarantine_for_endpoint(&mut self, device_id: &str, endpoint: &str) {
        if let Some(entry) = self
            .entries
            .get_mut(&(device_id.to_string(), endpoint.to_string()))
        {
            entry.consecutive_failures = 0;
            entry.quarantine_until_ms = 0;
        }
    }

    /// Clears quarantine for all endpoints belonging to `device_id` (e.g. on fresh mDNS discovery).
    pub fn clear_quarantine_for_device(&mut self, device_id: &str) {
        for ((dev, _), entry) in &mut self.entries {
            if dev == device_id {
                entry.consecutive_failures = 0;
                entry.quarantine_until_ms = 0;
            }
        }
    }

    /// Clears quarantine for all tracked endpoints whose IPv4 address belongs to `subnet/prefix_len`.
    pub fn clear_quarantine_for_subnet(&mut self, subnet_ip: Ipv4Addr, prefix_len: u8) {
        if prefix_len > 32 {
            return;
        }
        let mask: u32 = if prefix_len == 0 {
            0
        } else {
            !0u32 << (32 - prefix_len)
        };
        let target_net = u32::from(subnet_ip) & mask;
        for ((_, endpoint), entry) in &mut self.entries {
            if let Some(ep_v4) = extract_ipv4_from_endpoint(endpoint) {
                if (u32::from(ep_v4) & mask) == target_net {
                    entry.consecutive_failures = 0;
                    entry.quarantine_until_ms = 0;
                }
            }
        }
    }

    /// Clears quarantine across all tracked endpoints (e.g. on OS network-change event).
    pub fn clear_all_quarantines(&mut self) {
        for entry in self.entries.values_mut() {
            entry.consecutive_failures = 0;
            entry.quarantine_until_ms = 0;
        }
    }
}

fn extract_ipv4_from_endpoint(endpoint: &str) -> Option<Ipv4Addr> {
    let trimmed = endpoint.trim();
    let without_scheme = match trimmed.split_once("://") {
        Some((_, rest)) => rest,
        None => trimmed,
    };
    let authority = without_scheme.split('/').next().unwrap_or(without_scheme);
    if let Ok(sock) = authority.parse::<SocketAddrV4>() {
        return Some(*sock.ip());
    }
    if let Ok(ip) = authority.parse::<Ipv4Addr>() {
        return Some(ip);
    }
    if let Some((host, _port)) = authority.rsplit_once(':') {
        let bare = host.trim_start_matches('[').trim_end_matches(']');
        if let Ok(ip) = bare.parse::<Ipv4Addr>() {
            return Some(ip);
        }
        if let Ok(v6) = bare.parse::<Ipv6Addr>() {
            return v6.to_ipv4_mapped();
        }
    }
    None
}

/// A single scheduled Happy-Eyeballs probe entry.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ScheduledProbe {
    pub probe_id: u64,
    pub device_id: String,
    pub endpoint: String,
    pub tier: RouteTier,
    pub delay_ms: u64,
    pub connect_timeout_ms: u64,
    pub probe_timeout_ms: u64,
    pub ewma_rtt_ms: Option<f64>,
}

/// Deterministic Happy-Eyeballs probe planner (RFC-004 v2.1 §3.2.1).
#[derive(Debug, Default, Clone, Copy)]
pub struct HappyEyeballsPlanner;

impl HappyEyeballsPlanner {
    /// Builds a deterministically sorted probe plan, excluding blacklisted (`Excluded`)
    /// and currently quarantined endpoints.
    ///
    /// Order: `(delay_ms ASC, tier DESC, ewma_rtt_ms ASC, endpoint ASC)`.
    pub fn build_probe_plan(
        candidates: &[LocalRouteCandidate],
        breaker: &EndpointCircuitBreaker,
        enable_wan_relay: bool,
        now_ms: u64,
    ) -> Vec<ScheduledProbe> {
        let mut deduped: BTreeMap<(String, String), RouteTier> = BTreeMap::new();
        for cand in candidates {
            let mut effective = cand.clone();
            effective.enable_wan_relay = enable_wan_relay;
            let tier = classify_local_candidate(&effective);
            if tier.is_excluded() {
                continue;
            }
            if breaker.is_quarantined(&cand.device_id, &cand.endpoint, now_ms) {
                continue;
            }
            deduped
                .entry((cand.device_id.clone(), cand.endpoint.clone()))
                .and_modify(|existing| {
                    if tier > *existing {
                        *existing = tier;
                    }
                })
                .or_insert(tier);
        }

        let mut plan: Vec<ScheduledProbe> = deduped
            .into_iter()
            .map(|((device_id, endpoint), tier)| {
                let ewma_rtt_ms = breaker.ewma_rtt_ms(&device_id, &endpoint);
                ScheduledProbe {
                    probe_id: 0,
                    device_id,
                    endpoint,
                    tier,
                    delay_ms: tier.stagger_delay_ms(),
                    connect_timeout_ms: tier.connect_timeout_ms(),
                    probe_timeout_ms: tier.probe_timeout_ms(),
                    ewma_rtt_ms,
                }
            })
            .collect();

        plan.sort_by(|a, b| {
            a.delay_ms
                .cmp(&b.delay_ms)
                .then_with(|| b.tier.cmp(&a.tier))
                .then_with(|| {
                    a.ewma_rtt_ms
                        .unwrap_or(f64::INFINITY)
                        .total_cmp(&b.ewma_rtt_ms.unwrap_or(f64::INFINITY))
                })
                .then_with(|| a.endpoint.cmp(&b.endpoint))
                .then_with(|| a.device_id.cmp(&b.device_id))
        });

        for (idx, probe) in plan.iter_mut().enumerate() {
            probe.probe_id = (idx as u64) + 1;
        }
        plan
    }
}

/// Winning probe record locked by a `SingleWinnerProbeRound`.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ProbeWinner {
    pub probe_id: u64,
    pub tier: RouteTier,
    pub rtt_ms: f64,
}

/// Decision returned when reporting a probe completion to `SingleWinnerProbeRound`.
#[derive(Debug, Clone, PartialEq)]
pub enum ProbeDecision {
    /// First valid winner locked the round; caller MUST cancel all `cancel_probe_ids`.
    Winner {
        probe_attempt_id: u64,
        winner_probe_id: u64,
        tier: RouteTier,
        rtt_ms: f64,
        cancel_probe_ids: Vec<u64>,
    },
    /// Round already has a locked winner; this late/secondary probe must be discarded.
    IgnoredAlreadyWon { winner_probe_id: u64 },
    /// Probe ID is not active in this round (unknown, already failed, or excluded tier).
    UnknownProbe { probe_id: u64 },
}

/// Single-winner coordination state for a concurrent Happy-Eyeballs probe attempt.
#[derive(Debug, Clone)]
pub struct SingleWinnerProbeRound {
    probe_attempt_id: u64,
    active_probe_ids: BTreeSet<u64>,
    winner: Option<ProbeWinner>,
}

impl SingleWinnerProbeRound {
    pub fn new(probe_attempt_id: u64, probe_ids: impl IntoIterator<Item = u64>) -> Self {
        Self {
            probe_attempt_id,
            active_probe_ids: probe_ids.into_iter().collect(),
            winner: None,
        }
    }

    pub fn from_plan(probe_attempt_id: u64, plan: &[ScheduledProbe]) -> Self {
        Self::new(probe_attempt_id, plan.iter().map(|p| p.probe_id))
    }

    pub fn probe_attempt_id(&self) -> u64 {
        self.probe_attempt_id
    }

    pub fn winner(&self) -> Option<&ProbeWinner> {
        self.winner.as_ref()
    }

    pub fn active_probe_ids(&self) -> Vec<u64> {
        self.active_probe_ids.iter().copied().collect()
    }

    /// Removes a failed probe from the active set (no-op if the round already won).
    pub fn report_failure(&mut self, probe_id: u64) -> bool {
        if self.winner.is_some() {
            return false;
        }
        self.active_probe_ids.remove(&probe_id)
    }

    /// Reports a successful probe. The first valid active probe locks the round and returns
    /// `ProbeDecision::Winner { cancel_probe_ids, .. }`. Any subsequent success returns
    /// `ProbeDecision::IgnoredAlreadyWon`.
    pub fn report_success(
        &mut self,
        probe_id: u64,
        tier: RouteTier,
        rtt_ms: f64,
    ) -> ProbeDecision {
        if let Some(ref winner) = self.winner {
            return ProbeDecision::IgnoredAlreadyWon {
                winner_probe_id: winner.probe_id,
            };
        }
        if tier.is_excluded() || !self.active_probe_ids.contains(&probe_id) {
            return ProbeDecision::UnknownProbe { probe_id };
        }
        let sanitized_rtt = if rtt_ms.is_finite() && rtt_ms >= 0.0 {
            rtt_ms
        } else {
            0.0
        };
        let cancel_probe_ids: Vec<u64> = self
            .active_probe_ids
            .iter()
            .copied()
            .filter(|&id| id != probe_id)
            .collect();
        self.active_probe_ids.clear();
        self.winner = Some(ProbeWinner {
            probe_id,
            tier,
            rtt_ms: sanitized_rtt,
        });
        ProbeDecision::Winner {
            probe_attempt_id: self.probe_attempt_id,
            winner_probe_id: probe_id,
            tier,
            rtt_ms: sanitized_rtt,
            cancel_probe_ids,
        }
    }
}

/// Device class weights used for deterministic single-owner channel arbitration (§3.2.3).
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Serialize, Deserialize)]
#[repr(u8)]
pub enum DeviceClass {
    Desktop = 0,
    Mobile = 1,
    Extension = 2,
}

impl DeviceClass {
    pub const fn weight(self) -> u8 {
        self as u8
    }
}

/// Deterministically selects the single channel owner between two peers (§3.2.3).
///
/// Higher `DeviceClass` weight wins (`Extension (2) > Mobile (1) > Desktop (0)`);
/// ties break to the lexicographically smaller `device_id`.
pub fn determine_channel_owner<'a>(
    a_id: &'a str,
    a_class: DeviceClass,
    b_id: &'a str,
    b_class: DeviceClass,
) -> &'a str {
    match a_class.weight().cmp(&b_class.weight()) {
        std::cmp::Ordering::Greater => a_id,
        std::cmp::Ordering::Less => b_id,
        std::cmp::Ordering::Equal => {
            if a_id <= b_id {
                a_id
            } else {
                b_id
            }
        }
    }
}

/// Active primary or staged candidate channel slot.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ChannelSlot {
    pub generation: u64,
    pub tier: RouteTier,
    pub endpoint: String,
    pub activated_at_ms: u64,
}

/// Demoted old primary slot kept read-only solely for in-flight responses until drained or timed out.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct DrainingSlot {
    pub generation: u64,
    pub tier: RouteTier,
    pub endpoint: String,
    pub drain_deadline_ms: u64,
    pub in_flight: u32,
}

/// Slot classification for an incoming frame's `channelGeneration`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum GenerationSlot {
    Primary,
    Candidate,
    DrainingResponse,
}

/// Result of atomically promoting a candidate channel to primary.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ChannelPromoteOutcome {
    pub new_primary: ChannelSlot,
    pub draining: Option<DrainingSlot>,
}

/// Errors produced by `ChannelGenerationArbiter`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ChannelError {
    StaleChannelGeneration {
        status_code: u16,
        code: &'static str,
        received_gen: u64,
        current_primary_gen: u64,
    },
    InvalidGenerationOrder {
        new_gen: u64,
        expected_old_gen: u64,
        actual_primary_gen: u64,
    },
    ExcludedRouteTier,
    NoPrimaryChannel,
}

impl std::fmt::Display for ChannelError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::StaleChannelGeneration {
                status_code,
                code,
                received_gen,
                current_primary_gen,
            } => write!(
                f,
                "{code} ({status_code}): stale channelGeneration {received_gen} (primary={current_primary_gen})"
            ),
            Self::InvalidGenerationOrder {
                new_gen,
                expected_old_gen,
                actual_primary_gen,
            } => write!(
                f,
                "invalid channel promotion: new_gen={new_gen}, old_gen={expected_old_gen}, primary_gen={actual_primary_gen}"
            ),
            Self::ExcludedRouteTier => write!(f, "cannot activate or promote an Excluded route tier"),
            Self::NoPrimaryChannel => write!(f, "no primary channel is currently installed"),
        }
    }
}

impl std::error::Error for ChannelError {}

/// Single-owner make-before-break dual-slot channel generation state machine (§3.2.3).
#[derive(Debug, Clone)]
pub struct ChannelGenerationArbiter {
    next_gen: u64,
    primary_slot: Option<ChannelSlot>,
    candidate_slot: Option<ChannelSlot>,
    draining_slot: Option<DrainingSlot>,
}

impl Default for ChannelGenerationArbiter {
    fn default() -> Self {
        Self::new()
    }
}

impl ChannelGenerationArbiter {
    pub fn new() -> Self {
        Self {
            next_gen: 1,
            primary_slot: None,
            candidate_slot: None,
            draining_slot: None,
        }
    }

    /// Initializes an arbiter with an already active primary channel slot.
    pub fn with_initial_primary(
        gen: u64,
        tier: RouteTier,
        endpoint: impl Into<String>,
        now_ms: u64,
    ) -> Result<Self, ChannelError> {
        if tier.is_excluded() {
            return Err(ChannelError::ExcludedRouteTier);
        }
        if gen == 0 {
            return Err(ChannelError::InvalidGenerationOrder {
                new_gen: gen,
                expected_old_gen: 0,
                actual_primary_gen: 0,
            });
        }
        Ok(Self {
            next_gen: gen.saturating_add(1),
            primary_slot: Some(ChannelSlot {
                generation: gen,
                tier,
                endpoint: endpoint.into(),
                activated_at_ms: now_ms,
            }),
            candidate_slot: None,
            draining_slot: None,
        })
    }

    pub fn primary_slot(&self) -> Option<&ChannelSlot> {
        self.primary_slot.as_ref()
    }

    pub fn candidate_slot(&self) -> Option<&ChannelSlot> {
        self.candidate_slot.as_ref()
    }

    pub fn draining_slot(&self) -> Option<&DrainingSlot> {
        self.draining_slot.as_ref()
    }

    /// Allocates the next strictly monotonic `channelGeneration` (`>= 1`).
    pub fn allocate_next_generation(&mut self) -> u64 {
        let gen = self.next_gen;
        self.next_gen = self
            .next_gen
            .checked_add(1)
            .expect("channelGeneration overflow");
        gen
    }

    /// Stages a make-before-break candidate slot prior to promotion.
    pub fn stage_candidate(
        &mut self,
        gen: u64,
        tier: RouteTier,
        endpoint: impl Into<String>,
        now_ms: u64,
    ) -> Result<&ChannelSlot, ChannelError> {
        if tier.is_excluded() {
            return Err(ChannelError::ExcludedRouteTier);
        }
        let primary_gen = self.primary_slot.as_ref().map_or(0, |s| s.generation);
        if gen == 0 || gen <= primary_gen {
            return Err(ChannelError::InvalidGenerationOrder {
                new_gen: gen,
                expected_old_gen: primary_gen,
                actual_primary_gen: primary_gen,
            });
        }
        self.next_gen = self.next_gen.max(gen.saturating_add(1));
        self.candidate_slot = Some(ChannelSlot {
            generation: gen,
            tier,
            endpoint: endpoint.into(),
            activated_at_ms: now_ms,
        });
        Ok(self.candidate_slot.as_ref().expect("candidate just set"))
    }

    /// Checks whether promoting to `target_tier` satisfies tier superiority,
    /// `REQUIRED_CONSECUTIVE_PROBES` (2), and `DWELL_HYSTERESIS_MS` (15s) or OS network change.
    pub fn can_promote(
        &self,
        target_tier: RouteTier,
        consecutive_probe_successes: u32,
        os_network_changed: bool,
        now_ms: u64,
    ) -> bool {
        if target_tier.is_excluded() || consecutive_probe_successes < REQUIRED_CONSECUTIVE_PROBES {
            return false;
        }
        let Some(ref primary) = self.primary_slot else {
            return true;
        };
        if target_tier <= primary.tier {
            return false;
        }
        os_network_changed || now_ms.saturating_sub(primary.activated_at_ms) >= DWELL_HYSTERESIS_MS
    }

    /// Atomically promotes a new channel generation (`new_gen`) replacing `old_gen`.
    ///
    /// Verifies `new_gen > primary.gen && old_gen == primary.gen`, moves the old primary into
    /// `draining_slot` (read-only until `in_flight == 0` or `now_ms >= drain_deadline_ms`),
    /// and installs the new primary slot.
    pub fn promote_candidate(
        &mut self,
        new_gen: u64,
        old_gen: u64,
        new_tier: RouteTier,
        new_endpoint: impl Into<String>,
        now_ms: u64,
    ) -> Result<ChannelPromoteOutcome, ChannelError> {
        self.promote_candidate_with_in_flight(new_gen, old_gen, new_tier, new_endpoint, 0, now_ms)
    }

    /// Variant of [`Self::promote_candidate`] that records the initial `in_flight` request count
    /// carried over into `draining_slot`.
    pub fn promote_candidate_with_in_flight(
        &mut self,
        new_gen: u64,
        old_gen: u64,
        new_tier: RouteTier,
        new_endpoint: impl Into<String>,
        old_in_flight: u32,
        now_ms: u64,
    ) -> Result<ChannelPromoteOutcome, ChannelError> {
        if new_tier.is_excluded() {
            return Err(ChannelError::ExcludedRouteTier);
        }

        let draining = match self.primary_slot.as_ref() {
            Some(primary) => {
                if old_gen != primary.generation || new_gen <= primary.generation {
                    return Err(ChannelError::InvalidGenerationOrder {
                        new_gen,
                        expected_old_gen: old_gen,
                        actual_primary_gen: primary.generation,
                    });
                }
                let old_primary = self.primary_slot.take().expect("checked Some");
                Some(DrainingSlot {
                    generation: old_primary.generation,
                    tier: old_primary.tier,
                    endpoint: old_primary.endpoint,
                    drain_deadline_ms: now_ms.saturating_add(DRAIN_TIMEOUT_MS),
                    in_flight: old_in_flight,
                })
            }
            None => {
                if old_gen != 0 || new_gen == 0 {
                    return Err(ChannelError::InvalidGenerationOrder {
                        new_gen,
                        expected_old_gen: old_gen,
                        actual_primary_gen: 0,
                    });
                }
                None
            }
        };

        let new_primary = ChannelSlot {
            generation: new_gen,
            tier: new_tier,
            endpoint: new_endpoint.into(),
            activated_at_ms: now_ms,
        };
        self.primary_slot = Some(new_primary.clone());
        self.draining_slot = draining.clone();
        if self
            .candidate_slot
            .as_ref()
            .is_some_and(|c| c.generation <= new_gen)
        {
            self.candidate_slot = None;
        }
        self.next_gen = self.next_gen.max(new_gen.saturating_add(1));

        Ok(ChannelPromoteOutcome {
            new_primary,
            draining,
        })
    }

    /// Decrements `draining_slot.in_flight`; if it reaches `0`, closes the draining slot early.
    pub fn complete_draining_in_flight(&mut self) -> bool {
        if let Some(ref mut d) = self.draining_slot {
            d.in_flight = d.in_flight.saturating_sub(1);
            if d.in_flight == 0 {
                self.draining_slot = None;
                return true;
            }
        }
        false
    }

    /// Reaps `draining_slot` if its drain deadline has elapsed (`now_ms >= drain_deadline_ms`)
    /// or if it has no remaining in-flight responses.
    pub fn reap_draining(&mut self, now_ms: u64) -> bool {
        if let Some(ref d) = self.draining_slot {
            if d.in_flight == 0 || now_ms >= d.drain_deadline_ms {
                self.draining_slot = None;
                return true;
            }
        }
        false
    }

    /// Validates an incoming frame's `channelGeneration` against active slots.
    ///
    /// - `gen == primary.gen` -> `Ok(GenerationSlot::Primary)`
    /// - `gen == candidate.gen` -> `Ok(GenerationSlot::Candidate)`
    /// - `is_in_flight_response && gen == draining.gen && now_ms <= draining.drain_deadline_ms`
    ///   -> `Ok(GenerationSlot::DrainingResponse)`
    /// - Otherwise -> `Err(ChannelError::StaleChannelGeneration { status_code: 409, code: "L1_STALE_CHANNEL_GEN", .. })`
    pub fn validate_incoming_generation(
        &self,
        gen: u64,
        is_in_flight_response: bool,
        now_ms: u64,
    ) -> Result<GenerationSlot, ChannelError> {
        if let Some(ref primary) = self.primary_slot {
            if gen == primary.generation {
                return Ok(GenerationSlot::Primary);
            }
        }
        if let Some(ref candidate) = self.candidate_slot {
            if gen == candidate.generation {
                return Ok(GenerationSlot::Candidate);
            }
        }
        if is_in_flight_response {
            if let Some(ref draining) = self.draining_slot {
                if gen == draining.generation && now_ms <= draining.drain_deadline_ms {
                    return Ok(GenerationSlot::DrainingResponse);
                }
            }
        }
        let current_primary_gen = self.primary_slot.as_ref().map_or(0, |s| s.generation);
        Err(ChannelError::StaleChannelGeneration {
            status_code: STALE_CHANNEL_GEN_STATUS,
            code: STALE_CHANNEL_GEN_CODE,
            received_gen: gen,
            current_primary_gen,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn mk_candidate(
        endpoint: &str,
        ip: Option<IpAddr>,
        prefix_len: u8,
        if_name: Option<&str>,
        kind: InterfaceKind,
        is_on_link: bool,
    ) -> LocalRouteCandidate {
        LocalRouteCandidate {
            device_id: "npd_peer1".to_string(),
            endpoint: endpoint.to_string(),
            ip,
            prefix_len,
            interface_name: if_name.map(str::to_string),
            interface_kind: kind,
            is_on_link,
            enable_wan_relay: false,
        }
    }

    #[test]
    fn route_tier_weights_timeouts_and_delays_match_rfc() {
        assert_eq!(RouteTier::Tier1A.priority_weight(), 110);
        assert_eq!(RouteTier::Tier1B.priority_weight(), 100);
        assert_eq!(RouteTier::Tier2.priority_weight(), 60);
        assert_eq!(RouteTier::Tier3.priority_weight(), 20);
        assert_eq!(RouteTier::Excluded.priority_weight(), 0);

        assert!(RouteTier::Tier1A > RouteTier::Tier1B);
        assert!(RouteTier::Tier1B > RouteTier::Tier2);
        assert!(RouteTier::Tier2 > RouteTier::Tier3);
        assert!(RouteTier::Tier3 > RouteTier::Excluded);

        assert_eq!(RouteTier::Tier1A.connect_timeout_ms(), 300);
        assert_eq!(RouteTier::Tier1A.probe_timeout_ms(), 600);
        assert_eq!(RouteTier::Tier1A.stagger_delay_ms(), 0);

        assert_eq!(RouteTier::Tier1B.connect_timeout_ms(), 300);
        assert_eq!(RouteTier::Tier1B.probe_timeout_ms(), 600);
        assert_eq!(RouteTier::Tier1B.stagger_delay_ms(), 0);

        assert_eq!(RouteTier::Tier2.connect_timeout_ms(), 800);
        assert_eq!(RouteTier::Tier2.probe_timeout_ms(), 1_500);
        assert_eq!(RouteTier::Tier2.stagger_delay_ms(), 350);

        assert_eq!(RouteTier::Tier3.connect_timeout_ms(), 2_000);
        assert_eq!(RouteTier::Tier3.probe_timeout_ms(), 4_000);
        assert_eq!(RouteTier::Tier3.stagger_delay_ms(), 1_200);
    }

    #[test]
    fn valid_host_ipv4_fixes_dot1_bug_and_rejects_exclusions() {
        // RFC F5 `.1` fix: Parallels / vmnet host gateways are valid host IPs!
        assert!(is_valid_host_ipv4(Ipv4Addr::new(10, 200, 0, 1), 24));
        assert!(is_valid_host_ipv4(Ipv4Addr::new(192, 168, 64, 1), 24));

        // Network & broadcast addresses rejected for prefix <= 30
        assert!(!is_valid_host_ipv4(Ipv4Addr::new(10, 200, 0, 0), 24));
        assert!(!is_valid_host_ipv4(Ipv4Addr::new(10, 200, 0, 255), 24));
        assert!(!is_valid_host_ipv4(Ipv4Addr::new(192, 168, 1, 0), 30));
        assert!(!is_valid_host_ipv4(Ipv4Addr::new(192, 168, 1, 3), 30));
        assert!(is_valid_host_ipv4(Ipv4Addr::new(192, 168, 1, 1), 30));
        assert!(is_valid_host_ipv4(Ipv4Addr::new(192, 168, 1, 2), 30));

        // /23 subnet where .0.255 and .1.0 are valid host IPs
        assert!(is_valid_host_ipv4(Ipv4Addr::new(10, 0, 0, 255), 23));
        assert!(is_valid_host_ipv4(Ipv4Addr::new(10, 0, 1, 0), 23));
        assert!(!is_valid_host_ipv4(Ipv4Addr::new(10, 0, 0, 0), 23));
        assert!(!is_valid_host_ipv4(Ipv4Addr::new(10, 0, 1, 255), 23));

        // RFC 3021 /31 and host /32
        assert!(is_valid_host_ipv4(Ipv4Addr::new(10, 0, 0, 0), 31));
        assert!(is_valid_host_ipv4(Ipv4Addr::new(10, 0, 0, 1), 31));
        assert!(is_valid_host_ipv4(Ipv4Addr::new(10, 0, 0, 5), 32));
        assert!(!is_valid_host_ipv4(Ipv4Addr::new(10, 0, 0, 5), 33));

        // Always-rejected ranges
        assert!(!is_valid_host_ipv4(Ipv4Addr::new(0, 0, 0, 1), 24));
        assert!(!is_valid_host_ipv4(Ipv4Addr::new(127, 0, 0, 1), 8));
        assert!(!is_valid_host_ipv4(Ipv4Addr::new(198, 18, 0, 1), 15));
        assert!(!is_valid_host_ipv4(Ipv4Addr::new(198, 19, 255, 254), 15));
        assert!(is_valid_host_ipv4(Ipv4Addr::new(198, 17, 0, 1), 24));
        assert!(is_valid_host_ipv4(Ipv4Addr::new(198, 20, 0, 1), 24));
        assert!(!is_valid_host_ipv4(Ipv4Addr::new(224, 0, 0, 1), 24));
        assert!(!is_valid_host_ipv4(Ipv4Addr::new(239, 255, 255, 250), 24));
        assert!(!is_valid_host_ipv4(Ipv4Addr::new(240, 0, 0, 1), 24));
        assert!(!is_valid_host_ipv4(Ipv4Addr::new(255, 255, 255, 255), 32));
    }

    #[test]
    fn excluded_ip_covers_ipv4_and_ipv6() {
        assert!(is_excluded_ip(IpAddr::V6(Ipv6Addr::LOCALHOST)));
        assert!(is_excluded_ip(IpAddr::V6(Ipv6Addr::UNSPECIFIED)));
        assert!(is_excluded_ip(IpAddr::V6("ff02::1".parse().unwrap())));
        assert!(is_excluded_ip(IpAddr::V6(
            "::ffff:198.18.0.5".parse().unwrap()
        )));
        assert!(!is_excluded_ip(IpAddr::V6("fd00::1".parse().unwrap())));
        assert!(!is_excluded_ip(IpAddr::V6("fe80::1".parse().unwrap())));
    }

    #[test]
    fn interface_name_classification_is_case_insensitive() {
        assert_eq!(
            classify_interface_name("AWDL0"),
            Some(InterfaceKind::ProprietaryUnroutable)
        );
        assert_eq!(
            classify_interface_name("llw0"),
            Some(InterfaceKind::ProprietaryUnroutable)
        );
        assert_eq!(
            classify_interface_name("anpi1"),
            Some(InterfaceKind::ProprietaryUnroutable)
        );
        assert_eq!(
            classify_interface_name("rmnet_data0"),
            Some(InterfaceKind::Cellular)
        );
        assert_eq!(
            classify_interface_name("pdp_ip0"),
            Some(InterfaceKind::Cellular)
        );
        assert_eq!(
            classify_interface_name("docker0"),
            Some(InterfaceKind::ContainerIsolated)
        );
        assert_eq!(
            classify_interface_name("veth9a8b7c"),
            Some(InterfaceKind::ContainerIsolated)
        );
        assert_eq!(
            classify_interface_name("bridge100"),
            Some(InterfaceKind::VmOrThunderboltBridge)
        );
        assert_eq!(
            classify_interface_name("vmnet8"),
            Some(InterfaceKind::VmOrThunderboltBridge)
        );
        assert_eq!(
            classify_interface_name("vEthernet (Default Switch)"),
            Some(InterfaceKind::VmOrThunderboltBridge)
        );
        assert_eq!(
            classify_interface_name("virbr0"),
            Some(InterfaceKind::VmOrThunderboltBridge)
        );
        assert_eq!(classify_interface_name("utun4"), Some(InterfaceKind::Tunnel));
        assert_eq!(
            classify_interface_name("tailscale0"),
            Some(InterfaceKind::Tunnel)
        );
        assert_eq!(classify_interface_name("wg0"), Some(InterfaceKind::Tunnel));
        assert_eq!(
            classify_interface_name("zt12345"),
            Some(InterfaceKind::Tunnel)
        );
        assert_eq!(classify_interface_name("tun0"), Some(InterfaceKind::Tunnel));
        assert_eq!(
            classify_interface_name("Wintun0"),
            Some(InterfaceKind::Tunnel)
        );
        assert_eq!(classify_interface_name("en0"), None);
    }

    #[test]
    fn classify_local_candidate_all_tiers_and_edge_cases() {
        // On-link Ethernet -> Tier1A
        let eth = mk_candidate(
            "192.168.1.20:42100",
            Some(IpAddr::V4(Ipv4Addr::new(192, 168, 1, 20))),
            24,
            Some("en0"),
            InterfaceKind::WiredEthernet,
            true,
        );
        assert_eq!(classify_local_candidate(&eth), RouteTier::Tier1A);

        // On-link VM bridge with `.1` host IP -> Tier1A
        let bridge = mk_candidate(
            "10.200.0.1:42100",
            Some(IpAddr::V4(Ipv4Addr::new(10, 200, 0, 1))),
            24,
            Some("bridge100"),
            InterfaceKind::Unknown,
            true,
        );
        assert_eq!(classify_local_candidate(&bridge), RouteTier::Tier1A);

        // On-link Wi-Fi -> Tier1B
        let wifi = mk_candidate(
            "192.168.1.30:42100",
            Some(IpAddr::V4(Ipv4Addr::new(192, 168, 1, 30))),
            24,
            Some("en1"),
            InterfaceKind::Wifi,
            true,
        );
        assert_eq!(classify_local_candidate(&wifi), RouteTier::Tier1B);

        // Tunnel (even if marked on-link) -> Tier2
        let tailscale = mk_candidate(
            "100.80.1.2:42100",
            Some(IpAddr::V4(Ipv4Addr::new(100, 80, 1, 2))),
            32,
            Some("tailscale0"),
            InterfaceKind::Unknown,
            true,
        );
        assert_eq!(classify_local_candidate(&tailscale), RouteTier::Tier2);

        // Gateway-routed private IP -> Tier2
        let routed_priv = mk_candidate(
            "10.10.2.5:42100",
            Some(IpAddr::V4(Ipv4Addr::new(10, 10, 2, 5))),
            24,
            Some("en0"),
            InterfaceKind::WiredEthernet,
            false,
        );
        assert_eq!(classify_local_candidate(&routed_priv), RouteTier::Tier2);

        // Gateway-routed public IP (non-relay) -> Excluded
        let routed_pub = mk_candidate(
            "1.1.1.1:42100",
            Some(IpAddr::V4(Ipv4Addr::new(1, 1, 1, 1))),
            24,
            Some("en0"),
            InterfaceKind::WiredEthernet,
            false,
        );
        assert_eq!(classify_local_candidate(&routed_pub), RouteTier::Excluded);

        // Blacklisted interface name overrides Wifi kind -> Excluded
        let awdl = mk_candidate(
            "192.168.1.40:42100",
            Some(IpAddr::V4(Ipv4Addr::new(192, 168, 1, 40))),
            24,
            Some("awdl0"),
            InterfaceKind::Wifi,
            true,
        );
        assert_eq!(classify_local_candidate(&awdl), RouteTier::Excluded);

        // Isolated container routed (!is_on_link) -> Excluded
        let docker_routed = mk_candidate(
            "172.17.0.2:42100",
            Some(IpAddr::V4(Ipv4Addr::new(172, 17, 0, 2))),
            16,
            Some("docker0"),
            InterfaceKind::Unknown,
            false,
        );
        assert_eq!(
            classify_local_candidate(&docker_routed),
            RouteTier::Excluded
        );

        // Fake-IP -> Excluded even on tunnel
        let fake_ip = mk_candidate(
            "198.18.0.12:42100",
            Some(IpAddr::V4(Ipv4Addr::new(198, 18, 0, 12))),
            15,
            Some("utun3"),
            InterfaceKind::Tunnel,
            false,
        );
        assert_eq!(classify_local_candidate(&fake_ip), RouteTier::Excluded);

        // WAN relay gated by enable_wan_relay
        let mut relay = mk_candidate(
            "relay://eu.example:443",
            None,
            0,
            None,
            InterfaceKind::Relay,
            false,
        );
        assert_eq!(classify_local_candidate(&relay), RouteTier::Excluded);
        relay.enable_wan_relay = true;
        assert_eq!(classify_local_candidate(&relay), RouteTier::Tier3);
    }

    #[test]
    fn circuit_breaker_backoff_ewma_and_quarantine_clearing() {
        let mut cb = EndpointCircuitBreaker::new();
        let dev = "npd_peer1";
        let ep1 = "192.168.1.10:42100";
        let ep2 = "10.200.0.1:42100";

        // First failure does not quarantine
        cb.record_failure(dev, ep1, 1_000);
        assert!(!cb.is_quarantined(dev, ep1, 1_000));

        // 2nd -> 10s, 3rd -> 30s, 4th -> 120s, 5th -> 300s, 6th -> 300s
        cb.record_failure(dev, ep1, 2_000);
        assert!(cb.is_quarantined(dev, ep1, 11_999));
        assert!(!cb.is_quarantined(dev, ep1, 12_000));

        cb.record_failure(dev, ep1, 20_000);
        assert!(cb.is_quarantined(dev, ep1, 49_999));
        assert!(!cb.is_quarantined(dev, ep1, 50_000));

        cb.record_failure(dev, ep1, 60_000);
        assert!(cb.is_quarantined(dev, ep1, 179_999));
        assert!(!cb.is_quarantined(dev, ep1, 180_000));

        cb.record_failure(dev, ep1, 200_000);
        assert!(cb.is_quarantined(dev, ep1, 499_999));
        assert!(!cb.is_quarantined(dev, ep1, 500_000));

        cb.record_failure(dev, ep1, 600_000);
        assert_eq!(cb.state(dev, ep1).unwrap().quarantine_until_ms, 900_000);

        // Record success resets failures & updates EWMA (0.3 * rtt + 0.7 * prev)
        cb.record_success(dev, ep1, 10.0, 610_000);
        assert!(!cb.is_quarantined(dev, ep1, 610_000));
        assert_eq!(cb.state(dev, ep1).unwrap().consecutive_failures, 0);
        assert!((cb.ewma_rtt_ms(dev, ep1).unwrap() - 10.0).abs() < 1e-9);

        cb.record_success(dev, ep1, 20.0, 620_000);
        assert!((cb.ewma_rtt_ms(dev, ep1).unwrap() - 13.0).abs() < 1e-9);

        // Subnet clear only clears matching subnet
        cb.record_failure(dev, ep1, 700_000);
        cb.record_failure(dev, ep1, 700_100);
        cb.record_failure(dev, ep2, 700_000);
        cb.record_failure(dev, ep2, 700_100);
        assert!(cb.is_quarantined(dev, ep1, 701_000));
        assert!(cb.is_quarantined(dev, ep2, 701_000));

        cb.clear_quarantine_for_subnet(Ipv4Addr::new(192, 168, 1, 0), 24);
        assert!(!cb.is_quarantined(dev, ep1, 701_000));
        assert!(cb.is_quarantined(dev, ep2, 701_000));

        cb.clear_all_quarantines();
        assert!(!cb.is_quarantined(dev, ep2, 701_000));
    }

    #[test]
    fn happy_eyeballs_planner_sorts_staggers_and_filters_quarantined() {
        let mut cb = EndpointCircuitBreaker::new();
        cb.record_success("npd_peer1", "192.168.1.30:42100", 8.0, 1_000);
        cb.record_success("npd_peer1", "192.168.1.25:42100", 2.0, 1_000);
        // Quarantine one Tier1A endpoint
        cb.record_failure("npd_peer1", "10.200.0.9:42100", 1_000);
        cb.record_failure("npd_peer1", "10.200.0.9:42100", 1_100);

        let candidates = vec![
            mk_candidate(
                "relay://r1.example:443",
                None,
                0,
                None,
                InterfaceKind::Relay,
                false,
            ),
            mk_candidate(
                "100.64.0.9:42100",
                Some(IpAddr::V4(Ipv4Addr::new(100, 64, 0, 9))),
                32,
                Some("tailscale0"),
                InterfaceKind::Tunnel,
                false,
            ),
            mk_candidate(
                "192.168.1.30:42100",
                Some(IpAddr::V4(Ipv4Addr::new(192, 168, 1, 30))),
                24,
                Some("en1"),
                InterfaceKind::Wifi,
                true,
            ),
            mk_candidate(
                "192.168.1.25:42100",
                Some(IpAddr::V4(Ipv4Addr::new(192, 168, 1, 25))),
                24,
                Some("en1"),
                InterfaceKind::Wifi,
                true,
            ),
            mk_candidate(
                "10.200.0.1:42100",
                Some(IpAddr::V4(Ipv4Addr::new(10, 200, 0, 1))),
                24,
                Some("bridge100"),
                InterfaceKind::VmOrThunderboltBridge,
                true,
            ),
            mk_candidate(
                "10.200.0.9:42100",
                Some(IpAddr::V4(Ipv4Addr::new(10, 200, 0, 9))),
                24,
                Some("bridge100"),
                InterfaceKind::VmOrThunderboltBridge,
                true,
            ),
            mk_candidate(
                "198.18.0.1:42100",
                Some(IpAddr::V4(Ipv4Addr::new(198, 18, 0, 1))),
                15,
                Some("utun1"),
                InterfaceKind::Tunnel,
                false,
            ),
        ];

        // With WAN relay disabled
        let plan_no_relay = HappyEyeballsPlanner::build_probe_plan(&candidates, &cb, false, 2_000);
        let eps: Vec<&str> = plan_no_relay.iter().map(|p| p.endpoint.as_str()).collect();
        assert_eq!(
            eps,
            vec![
                "10.200.0.1:42100",  // delay 0, Tier1A
                "192.168.1.25:42100", // delay 0, Tier1B, RTT 2.0
                "192.168.1.30:42100", // delay 0, Tier1B, RTT 8.0
                "100.64.0.9:42100",   // delay 350, Tier2
            ]
        );
        assert_eq!(plan_no_relay[0].delay_ms, 0);
        assert_eq!(plan_no_relay[3].delay_ms, 350);
        assert_eq!(plan_no_relay[3].connect_timeout_ms, 800);
        assert_eq!(plan_no_relay[3].probe_timeout_ms, 1_500);

        // With WAN relay enabled
        let plan_relay = HappyEyeballsPlanner::build_probe_plan(&candidates, &cb, true, 2_000);
        assert_eq!(plan_relay.len(), 5);
        assert_eq!(plan_relay[4].endpoint, "relay://r1.example:443");
        assert_eq!(plan_relay[4].tier, RouteTier::Tier3);
        assert_eq!(plan_relay[4].delay_ms, 1_200);
        assert_eq!(plan_relay[4].connect_timeout_ms, 2_000);
        assert_eq!(plan_relay[4].probe_timeout_ms, 4_000);
    }

    #[test]
    fn single_winner_probe_round_locks_first_winner_and_cancels_others() {
        let mut round = SingleWinnerProbeRound::new(42, [1, 2, 3]);
        assert_eq!(round.probe_attempt_id(), 42);

        let d1 = round.report_success(2, RouteTier::Tier1B, 4.5);
        assert_eq!(
            d1,
            ProbeDecision::Winner {
                probe_attempt_id: 42,
                winner_probe_id: 2,
                tier: RouteTier::Tier1B,
                rtt_ms: 4.5,
                cancel_probe_ids: vec![1, 3],
            }
        );

        // Late higher- or lower-tier success is strictly ignored once won
        let d2 = round.report_success(1, RouteTier::Tier1A, 1.0);
        assert_eq!(d2, ProbeDecision::IgnoredAlreadyWon { winner_probe_id: 2 });
        assert!(round.active_probe_ids().is_empty());
    }

    #[test]
    fn channel_owner_and_make_before_break_generation_arbiter() {
        // Owner precedence: Extension > Mobile > Desktop, tie-break lex smaller device_id
        assert_eq!(
            determine_channel_owner("npd_z", DeviceClass::Extension, "npd_a", DeviceClass::Desktop),
            "npd_z"
        );
        assert_eq!(
            determine_channel_owner("npd_z", DeviceClass::Mobile, "npd_a", DeviceClass::Desktop),
            "npd_z"
        );
        assert_eq!(
            determine_channel_owner("npd_b", DeviceClass::Desktop, "npd_a", DeviceClass::Desktop),
            "npd_a"
        );

        let mut arbiter = ChannelGenerationArbiter::with_initial_primary(
            1,
            RouteTier::Tier2,
            "100.64.0.2:42100",
            10_000,
        )
        .unwrap();

        // Dwell hysteresis: < 15s without network change cannot promote
        assert!(!arbiter.can_promote(RouteTier::Tier1A, 2, false, 24_999));
        // Insufficient consecutive probes (< 2) cannot promote
        assert!(!arbiter.can_promote(RouteTier::Tier1A, 1, true, 30_000));
        // Same or lower tier cannot promote
        assert!(!arbiter.can_promote(RouteTier::Tier2, 5, true, 30_000));
        assert!(!arbiter.can_promote(RouteTier::Tier3, 5, true, 30_000));
        // Dwell satisfied (>= 15s) + 2 probes + higher tier -> allowed
        assert!(arbiter.can_promote(RouteTier::Tier1A, 2, false, 25_000));
        // OS network change bypasses dwell hysteresis
        assert!(arbiter.can_promote(RouteTier::Tier1A, 2, true, 12_000));

        // Stage candidate gen 2
        let gen2 = arbiter.allocate_next_generation();
        assert_eq!(gen2, 2);
        arbiter
            .stage_candidate(gen2, RouteTier::Tier1A, "10.200.0.1:42100", 25_000)
            .unwrap();
        assert_eq!(
            arbiter
                .validate_incoming_generation(1, false, 25_000)
                .unwrap(),
            GenerationSlot::Primary
        );
        assert_eq!(
            arbiter
                .validate_incoming_generation(2, false, 25_000)
                .unwrap(),
            GenerationSlot::Candidate
        );

        // Wrong old_gen or non-increasing new_gen rejected
        assert!(matches!(
            arbiter.promote_candidate(2, 99, RouteTier::Tier1A, "10.200.0.1:42100", 25_500),
            Err(ChannelError::InvalidGenerationOrder { .. })
        ));
        assert!(matches!(
            arbiter.promote_candidate(1, 1, RouteTier::Tier1A, "10.200.0.1:42100", 25_500),
            Err(ChannelError::InvalidGenerationOrder { .. })
        ));

        // Promote gen 1 -> gen 2 at t=25_500
        let outcome = arbiter
            .promote_candidate(2, 1, RouteTier::Tier1A, "10.200.0.1:42100", 25_500)
            .unwrap();
        assert_eq!(outcome.new_primary.generation, 2);
        assert_eq!(outcome.draining.as_ref().unwrap().generation, 1);
        assert_eq!(
            outcome.draining.as_ref().unwrap().drain_deadline_ms,
            25_500 + DRAIN_TIMEOUT_MS
        );

        // Gen 2 is now primary
        assert_eq!(
            arbiter
                .validate_incoming_generation(2, false, 26_000)
                .unwrap(),
            GenerationSlot::Primary
        );
        // Gen 1 in-flight response accepted within 2_000ms drain window
        assert_eq!(
            arbiter
                .validate_incoming_generation(1, true, 27_500)
                .unwrap(),
            GenerationSlot::DrainingResponse
        );
        // Gen 1 new push (not an in-flight response) rejected with 409 L1_STALE_CHANNEL_GEN
        assert_eq!(
            arbiter.validate_incoming_generation(1, false, 26_000),
            Err(ChannelError::StaleChannelGeneration {
                status_code: 409,
                code: "L1_STALE_CHANNEL_GEN",
                received_gen: 1,
                current_primary_gen: 2,
            })
        );
        // Gen 1 in-flight response AFTER drain deadline (27_501) rejected with 409 L1_STALE_CHANNEL_GEN
        assert_eq!(
            arbiter.validate_incoming_generation(1, true, 27_501),
            Err(ChannelError::StaleChannelGeneration {
                status_code: 409,
                code: "L1_STALE_CHANNEL_GEN",
                received_gen: 1,
                current_primary_gen: 2,
            })
        );

        // Drain early completion when in_flight reaches 0
        let gen3 = arbiter.allocate_next_generation();
        assert_eq!(gen3, 3);
        let outcome3 = arbiter
            .promote_candidate_with_in_flight(
                gen3,
                2,
                RouteTier::Tier1A,
                "192.168.1.50:42100",
                2,
                30_000,
            )
            .unwrap();
        assert_eq!(outcome3.draining.as_ref().unwrap().in_flight, 2);
        assert!(!arbiter.complete_draining_in_flight());
        assert_eq!(arbiter.draining_slot().unwrap().in_flight, 1);
        assert!(arbiter.complete_draining_in_flight());
        assert!(arbiter.draining_slot().is_none());
        assert_eq!(
            arbiter.validate_incoming_generation(2, true, 30_100),
            Err(ChannelError::StaleChannelGeneration {
                status_code: 409,
                code: "L1_STALE_CHANNEL_GEN",
                received_gen: 2,
                current_primary_gen: 3,
            })
        );
    }

    #[test]
    fn ipv6_ula_on_link_and_routed_classification() {
        let on_link_ula = mk_candidate(
            "[fd12:3456::1]:42100",
            Some(IpAddr::V6("fd12:3456::1".parse().unwrap())),
            64,
            Some("en0"),
            InterfaceKind::Unknown,
            true,
        );
        assert_eq!(classify_local_candidate(&on_link_ula), RouteTier::Tier1B);

        let routed_ula = mk_candidate(
            "[fd12:3456::1]:42100",
            Some(IpAddr::V6("fd12:3456::1".parse().unwrap())),
            64,
            Some("en0"),
            InterfaceKind::Unknown,
            false,
        );
        assert_eq!(classify_local_candidate(&routed_ula), RouteTier::Tier2);

        let cellular = mk_candidate(
            "10.1.2.3:42100",
            Some(IpAddr::V4(Ipv4Addr::new(10, 1, 2, 3))),
            24,
            Some("pdp_ip0"),
            InterfaceKind::Unknown,
            false,
        );
        assert_eq!(classify_local_candidate(&cellular), RouteTier::Excluded);
    }
}
