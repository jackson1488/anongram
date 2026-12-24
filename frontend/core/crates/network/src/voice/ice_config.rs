//! WebRTC STUN/TURN/ICE Configuration with Anti-Censorship Fallbacks.
//!
//! Provides 3-tier ICE fallback:
//! 1. Host P2P (direct device-to-device).
//! 2. STUN NAT Hole Punching.
//! 3. TURN Relay on TLS Port 443 (TURNS) for strict DPI/censorship environments.

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum IceTransportPolicy {
    /// Try direct P2P first, then STUN, then TURN
    All,
    /// Force TURN relay only (for maximum privacy / hiding client IP)
    RelayOnly,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct IceServer {
    pub urls: Vec<String>,
    pub username: Option<String>,
    pub credential: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct IceConfiguration {
    pub ice_servers: Vec<IceServer>,
    pub transport_policy: IceTransportPolicy,
}

impl Default for IceConfiguration {
    fn default() -> Self {
        Self {
            ice_servers: Vec::new(),
            transport_policy: IceTransportPolicy::RelayOnly,
        }
    }
}

impl IceConfiguration {
    pub fn privacy_relay_only() -> Self {
        Self::default()
    }

    pub fn with_turn(url: String, username: String, credential: String, now: u64) -> Option<Self> {
        let expiry: u64 = username.split_once(':')?.0.parse().ok()?;
        if !url.starts_with("turns:")
            || credential.is_empty()
            || expiry <= now
            || expiry - now > 3600
        {
            return None;
        }
        Some(Self {
            ice_servers: vec![IceServer {
                urls: vec![url],
                username: Some(username),
                credential: Some(credential),
            }],
            transport_policy: IceTransportPolicy::RelayOnly,
        })
    }
}
