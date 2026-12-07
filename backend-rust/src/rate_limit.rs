use std::collections::{HashMap, VecDeque};
use std::net::SocketAddr;
use std::sync::{Arc, Mutex};

use axum::extract::ConnectInfo;
use axum::http::{HeaderMap, Request};
use rand::{rngs::OsRng, RngCore};
use sha2::{Digest, Sha256};

use crate::db::now_unix;
use crate::error::AppError;

const SALT_ROTATION_SECS: i64 = 24 * 3600;

struct SaltState {
    salt: [u8; 32],
    rotated_at: i64,
}

struct WindowBucket {
    hits: VecDeque<i64>,
}

struct QuotaBucket {
    entries: VecDeque<(i64, u64)>,
    total_bytes: u64,
}

/// Zero-IP-Leak in-memory Rate Limiter & WebSocket concurrency guard.
///
/// Raw client IP addresses are NEVER stored in RAM, SQLite, or logs:
/// every IP is immediately hashed with a 256-bit random salt rotated every 24h (`SHA-256(ip || daily_salt)`).
#[derive(Clone)]
pub struct RateLimiter {
    salt: Arc<Mutex<SaltState>>,
    windows: Arc<Mutex<HashMap<String, WindowBucket>>>,
    byte_quotas: Arc<Mutex<HashMap<String, QuotaBucket>>>,
    ws_per_ip: Arc<Mutex<HashMap<String, usize>>>,
}

/// RAII guard that decrements the active WebSocket counter for a hashed IP on drop.
pub struct WsConnGuard {
    limiter: RateLimiter,
    ip_hash: String,
}

impl Drop for WsConnGuard {
    fn drop(&mut self) {
        if let Ok(mut guard) = self.limiter.ws_per_ip.lock() {
            if let Some(cnt) = guard.get_mut(&self.ip_hash) {
                if *cnt <= 1 {
                    guard.remove(&self.ip_hash);
                } else {
                    *cnt -= 1;
                }
            }
        }
    }
}

impl Default for RateLimiter {
    fn default() -> Self {
        Self::new()
    }
}

impl RateLimiter {
    pub fn new() -> Self {
        let mut salt = [0u8; 32];
        OsRng.fill_bytes(&mut salt);
        Self {
            salt: Arc::new(Mutex::new(SaltState {
                salt,
                rotated_at: now_unix(),
            })),
            windows: Arc::new(Mutex::new(HashMap::new())),
            byte_quotas: Arc::new(Mutex::new(HashMap::new())),
            ws_per_ip: Arc::new(Mutex::new(HashMap::new())),
        }
    }

    /// Computes an irreversible 128-bit hex hash of the client IP using the current daily RAM salt.
    pub fn hash_client_ip(&self, headers: &HeaderMap, peer_addr: Option<SocketAddr>) -> String {
        let raw_ip = extract_raw_ip(headers, peer_addr);
        self.hash_str(&raw_ip)
    }

    pub fn hash_request_ip<B>(&self, req: &Request<B>) -> String {
        let peer = req.extensions().get::<ConnectInfo<SocketAddr>>().map(|c| c.0);
        self.hash_client_ip(req.headers(), peer)
    }

    fn hash_str(&self, raw: &str) -> String {
        let now = now_unix();
        let salt_bytes = if let Ok(mut s) = self.salt.lock() {
            if now - s.rotated_at >= SALT_ROTATION_SECS {
                OsRng.fill_bytes(&mut s.salt);
                s.rotated_at = now;
            }
            s.salt
        } else {
            [0u8; 32]
        };
        let mut hasher = Sha256::new();
        hasher.update(salt_bytes);
        hasher.update(b"|");
        hasher.update(raw.as_bytes());
        let digest = hasher.finalize();
        hex::encode(&digest[..16])
    }

    /// Sliding-window request rate check. Returns `Err(AppError::TooManyRequests)` if exceeded.
    pub fn check_rate(
        &self,
        scope: &str,
        key: &str,
        max_requests: usize,
        window_secs: i64,
    ) -> Result<(), AppError> {
        let now = now_unix();
        let cutoff = now - window_secs;
        let bucket_key = format!("{scope}:{key}");
        let mut guard = match self.windows.lock() {
            Ok(g) => g,
            Err(_) => return Ok(()),
        };
        let bucket = guard.entry(bucket_key).or_insert_with(|| WindowBucket {
            hits: VecDeque::with_capacity(max_requests.min(64)),
        });
        while let Some(&front) = bucket.hits.front() {
            if front <= cutoff {
                bucket.hits.pop_front();
            } else {
                break;
            }
        }
        if bucket.hits.len() >= max_requests {
            let oldest = bucket.hits.front().copied().unwrap_or(now);
            let retry_after = (oldest + window_secs - now).max(1);
            return Err(AppError::TooManyRequests {
                message: format!("rate_limited_{scope}"),
                locked_until: now + retry_after,
                retry_after_seconds: retry_after,
            });
        }
        bucket.hits.push_back(now);
        Ok(())
    }

    /// Sliding-window byte quota check (e.g. 300 MB / hour per account for media uploads).
    pub fn check_byte_quota(
        &self,
        scope: &str,
        key: &str,
        add_bytes: u64,
        max_bytes: u64,
        window_secs: i64,
    ) -> Result<(), AppError> {
        let now = now_unix();
        let cutoff = now - window_secs;
        let bucket_key = format!("{scope}:{key}");
        let mut guard = match self.byte_quotas.lock() {
            Ok(g) => g,
            Err(_) => return Ok(()),
        };
        let bucket = guard.entry(bucket_key).or_insert_with(|| QuotaBucket {
            entries: VecDeque::new(),
            total_bytes: 0,
        });
        while let Some(&(ts, sz)) = bucket.entries.front() {
            if ts <= cutoff {
                bucket.entries.pop_front();
                bucket.total_bytes = bucket.total_bytes.saturating_sub(sz);
            } else {
                break;
            }
        }
        if bucket.total_bytes.saturating_add(add_bytes) > max_bytes {
            let oldest = bucket.entries.front().map(|(ts, _)| *ts).unwrap_or(now);
            let retry_after = (oldest + window_secs - now).max(1);
            return Err(AppError::TooManyRequests {
                message: format!("quota_exceeded_{scope}"),
                locked_until: now + retry_after,
                retry_after_seconds: retry_after,
            });
        }
        bucket.entries.push_back((now, add_bytes));
        bucket.total_bytes = bucket.total_bytes.saturating_add(add_bytes);
        Ok(())
    }

    /// Acquires a concurrent WebSocket slot for `ip_hash` (max `max_conns` per hashed IP).
    pub fn acquire_ws_slot(&self, ip_hash: String, max_conns: usize) -> Result<WsConnGuard, AppError> {
        let now = now_unix();
        let mut guard = match self.ws_per_ip.lock() {
            Ok(g) => g,
            Err(_) => {
                return Ok(WsConnGuard {
                    limiter: self.clone(),
                    ip_hash,
                })
            }
        };
        let entry = guard.entry(ip_hash.clone()).or_insert(0);
        if *entry >= max_conns {
            return Err(AppError::TooManyRequests {
                message: "too_many_ws_connections".to_string(),
                locked_until: now + 15,
                retry_after_seconds: 15,
            });
        }
        *entry += 1;
        Ok(WsConnGuard {
            limiter: self.clone(),
            ip_hash,
        })
    }

    /// Prunes idle buckets to keep RAM bounded even under distributed IP scans.
    pub fn prune_stale(&self) {
        let now = now_unix();
        if let Ok(mut guard) = self.windows.lock() {
            guard.retain(|_, b| b.hits.back().map_or(false, |&ts| now - ts < 3600));
        }
        if let Ok(mut guard) = self.byte_quotas.lock() {
            guard.retain(|_, b| b.entries.back().map_or(false, |&(ts, _)| now - ts < 7200));
        }
    }
}

fn extract_raw_ip(headers: &HeaderMap, peer_addr: Option<SocketAddr>) -> String {
    if let Some(real_ip) = headers
        .get("x-real-ip")
        .and_then(|v| v.to_str().ok())
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        return real_ip.to_string();
    }
    if let Some(xff) = headers
        .get("x-forwarded-for")
        .and_then(|v| v.to_str().ok())
        .and_then(|s| s.split(',').next())
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        return xff.to_string();
    }
    peer_addr
        .map(|a| a.ip().to_string())
        .unwrap_or_else(|| "local".to_string())
}
