use std::collections::{HashMap, HashSet};
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};

use serde_json::json;
use tokio::sync::{mpsc, oneshot};

use crate::db::{now_unix, Db};
use crate::error::AppError;
use crate::rate_limit::RateLimiter;

pub type DeviceKey = (String, String);
type ContactInviteChecks = Mutex<HashMap<String, (DeviceKey, oneshot::Sender<bool>)>>;

struct ContactInviteCleanup<'a> {
    id: &'a str,
    checks: &'a ContactInviteChecks,
}

impl Drop for ContactInviteCleanup<'_> {
    fn drop(&mut self) {
        if let Ok(mut checks) = self.checks.lock() {
            checks.remove(self.id);
        }
    }
}

#[derive(Clone)]
struct DeviceSession {
    conn_id: u64,
    tx: mpsc::UnboundedSender<String>,
    foreground_online: bool,
}

/// In-memory WebSocket connection hub & device-link watcher registry.
#[derive(Clone)]
pub struct WsHub {
    next_conn_id: Arc<AtomicU64>,
    devices: Arc<Mutex<HashMap<DeviceKey, DeviceSession>>>,
    link_watchers: Arc<Mutex<HashMap<String, Vec<mpsc::UnboundedSender<String>>>>>,
    invite_checks: Arc<ContactInviteChecks>,
}

impl Default for WsHub {
    fn default() -> Self {
        Self::new()
    }
}

impl WsHub {
    pub fn new() -> Self {
        Self {
            next_conn_id: Arc::new(AtomicU64::new(1)),
            devices: Arc::new(Mutex::new(HashMap::new())),
            link_watchers: Arc::new(Mutex::new(HashMap::new())),
            invite_checks: Arc::new(Mutex::new(HashMap::new())),
        }
    }

    pub async fn confirm_contact_invite(&self, device: DeviceKey, actor: &str) -> bool {
        let request_id = crate::crypto_auth::random_hex(16);
        let (tx, rx) = oneshot::channel();
        if let Ok(mut checks) = self.invite_checks.lock() {
            if checks.len() >= 2048 {
                return false;
            }
            checks.insert(request_id.clone(), (device.clone(), tx));
        } else {
            return false;
        }
        let _cleanup = ContactInviteCleanup { id: &request_id, checks: &self.invite_checks };
        let request = json!({
            "type": "group_invite_contact_check",
            "requestId": request_id,
            "actorPublicId": actor,
        }).to_string();
        if self.send_to_device(&device.0, &device.1, &request) {
            // Keep the wait within the Android WebSocket-to-HTTP fallback budget.
            tokio::time::timeout(std::time::Duration::from_millis(750), rx)
                .await.ok().and_then(Result::ok).unwrap_or(false)
        } else {
            false
        }
    }

    pub fn resolve_contact_invite(
        &self,
        request_id: &str,
        public_id: &str,
        device_id: &str,
        allowed: bool,
    ) {
        if let Ok(mut checks) = self.invite_checks.lock() {
            if checks.get(request_id).is_some_and(|(expected, _)| {
                expected.0 == public_id && expected.1 == device_id
            }) {
                if let Some((_, tx)) = checks.remove(request_id) {
                    let _ = tx.send(allowed);
                }
            }
        }
    }

    pub fn register_device(
        &self,
        public_id: &str,
        device_id: &str,
        tx: mpsc::UnboundedSender<String>,
    ) -> u64 {
        let conn_id = self.next_conn_id.fetch_add(1, Ordering::Relaxed);
        let key = (public_id.to_string(), device_id.to_string());
        if let Ok(mut guard) = self.devices.lock() {
            if let Some(prev) = guard.insert(
                key,
                DeviceSession {
                    conn_id,
                    tx,
                    foreground_online: false,
                },
            ) {
                let _ = prev.tx.send(
                    json!({
                        "type": "session_replaced",
                        "reason": "new_connection"
                    })
                    .to_string(),
                );
            }
        }
        conn_id
    }

    pub fn unregister_device(&self, public_id: &str, device_id: &str, conn_id: u64) {
        let key = (public_id.to_string(), device_id.to_string());
        if let Ok(mut guard) = self.devices.lock() {
            if let Some(existing) = guard.get(&key) {
                if existing.conn_id == conn_id {
                    guard.remove(&key);
                }
            }
        }
    }

    /// Sends a serialized JSON frame to a specific `(public_id, device_id)` if online.
    pub fn send_to_device(&self, public_id: &str, device_id: &str, payload: &str) -> bool {
        let key = (public_id.to_string(), device_id.to_string());
        let tx = if let Ok(guard) = self.devices.lock() {
            guard.get(&key).map(|s| s.tx.clone())
        } else {
            None
        };
        if let Some(tx) = tx {
            tx.send(payload.to_string()).is_ok()
        } else {
            false
        }
    }

    /// Sends a serialized JSON frame to all currently connected devices of `public_id`.
    /// Returns the list of `device_id`s that received it.
    pub fn send_to_account_devices(&self, public_id: &str, payload: &str) -> Vec<String> {
        let targets: Vec<(String, mpsc::UnboundedSender<String>)> =
            if let Ok(guard) = self.devices.lock() {
                guard
                    .iter()
                    .filter(|((pid, _), _)| pid == public_id)
                    .map(|((_, did), sess)| (did.clone(), sess.tx.clone()))
                    .collect()
            } else {
                Vec::new()
            };

        let mut delivered = Vec::new();
        for (did, tx) in targets {
            if tx.send(payload.to_string()).is_ok() {
                delivered.push(did);
            }
        }
        delivered
    }

    /// Immediately disconnects a specific device (e.g., on `device/revoke`).
    pub fn disconnect_device(&self, public_id: &str, device_id: &str, notice: Option<&str>) {
        let key = (public_id.to_string(), device_id.to_string());
        let removed = if let Ok(mut guard) = self.devices.lock() {
            guard.remove(&key)
        } else {
            None
        };
        if let Some(sess) = removed {
            if let Some(msg) = notice {
                let _ = sess.tx.send(msg.to_string());
            }
            drop(sess);
        }
    }

    /// Immediately disconnects all active WS sessions for an account (e.g., on `account/burn`).
    pub fn disconnect_account(&self, public_id: &str, notice: Option<&str>) {
        let removed: Vec<DeviceSession> = if let Ok(mut guard) = self.devices.lock() {
            let keys: Vec<DeviceKey> = guard
                .keys()
                .filter(|(pid, _)| pid == public_id)
                .cloned()
                .collect();
            keys.into_iter().filter_map(|k| guard.remove(&k)).collect()
        } else {
            Vec::new()
        };

        for sess in removed {
            if let Some(msg) = notice {
                let _ = sess.tx.send(msg.to_string());
            }
            drop(sess);
        }
    }

    pub fn watch_link_session(&self, session_id: &str, tx: mpsc::UnboundedSender<String>) {
        if let Ok(mut guard) = self.link_watchers.lock() {
            guard
                .entry(session_id.to_string())
                .or_default()
                .push(tx);
        }
    }

    pub fn notify_link_session(&self, session_id: &str, payload: &str) {
        let watchers = if let Ok(mut guard) = self.link_watchers.lock() {
            guard.remove(session_id).unwrap_or_default()
        } else {
            Vec::new()
        };
        for tx in watchers {
            let _ = tx.send(payload.to_string());
        }
    }

    /// Returns true if at least one device for `public_id` currently holds an active WS session.
    pub fn set_device_foreground(
        &self,
        public_id: &str,
        device_id: &str,
        conn_id: u64,
        online: bool,
    ) {
        let key = (public_id.to_string(), device_id.to_string());
        if let Ok(mut guard) = self.devices.lock() {
            if let Some(sess) = guard.get_mut(&key) {
                if sess.conn_id == conn_id {
                    sess.foreground_online = online;
                }
            }
        }
    }

    pub fn is_account_online(&self, public_id: &str) -> bool {
        if let Ok(guard) = self.devices.lock() {
            guard
                .iter()
                .any(|((pid, _), s)| pid == public_id && s.foreground_online)
        } else {
            false
        }
    }

    /// Broadcasts a payload to every connected device on the relay.
    pub fn broadcast_all(&self, payload: &str) -> usize {
        let senders: Vec<mpsc::UnboundedSender<String>> = if let Ok(guard) = self.devices.lock() {
            guard.values().map(|s| s.tx.clone()).collect()
        } else {
            Vec::new()
        };
        let mut count = 0;
        for tx in senders {
            if tx.send(payload.to_string()).is_ok() {
                count += 1;
            }
        }
        count
    }

    /// Broadcasts a payload to every connected device except a single originating `conn_id`.
    pub fn broadcast_except_conn(&self, exclude_conn_id: u64, payload: &str) -> usize {
        let senders: Vec<mpsc::UnboundedSender<String>> = if let Ok(guard) = self.devices.lock() {
            guard
                .values()
                .filter(|s| s.conn_id != exclude_conn_id)
                .map(|s| s.tx.clone())
                .collect()
        } else {
            Vec::new()
        };
        let mut count = 0;
        for tx in senders {
            if tx.send(payload.to_string()).is_ok() {
                count += 1;
            }
        }
        count
    }

    /// Returns `(public_id, tx)` for every connected device except optional `exclude_conn_id`.
    pub fn list_connected_sessions(
        &self,
        exclude_conn_id: Option<u64>,
    ) -> Vec<(String, mpsc::UnboundedSender<String>)> {
        if let Ok(guard) = self.devices.lock() {
            guard
                .iter()
                .filter(|(_, s)| exclude_conn_id.map_or(true, |ex| s.conn_id != ex))
                .map(|((pid, _), s)| (pid.clone(), s.tx.clone()))
                .collect()
        } else {
            Vec::new()
        }
    }
}

/// Shared application state passed into Axum router handlers.
#[derive(Clone)]
pub struct AppState {
    pub db: Db,
    pub transfers_dir: PathBuf,
    pub ws_hub: WsHub,
    pub rate_limiter: RateLimiter,
    pub(crate) fcm: Option<Arc<crate::fcm::FcmSender>>,
    /// Per-blob set of actor IDs that already ACKed a media blob (prevents duplicate ACK abuse).
    pub media_acks: Arc<Mutex<HashMap<String, HashSet<String>>>>,
}

impl AppState {
    pub fn new(db: Db, transfers_dir: impl Into<PathBuf>) -> Self {
        let dir = transfers_dir.into();
        let _ = std::fs::create_dir_all(&dir);
        Self {
            db,
            transfers_dir: dir,
            ws_hub: WsHub::new(),
            rate_limiter: RateLimiter::new(),
            fcm: crate::fcm::FcmSender::configured(),
            media_acks: Arc::new(Mutex::new(HashMap::new())),
        }
    }

    /// Records a new server endpoint configuration and broadcasts a RotateServerEndpoint push
    /// event to connected WebSocket clients.
    pub fn push_endpoint_rotation(&self, new_endpoint: &str) -> Result<usize, AppError> {
        let now = now_unix();
        self.db.with_conn(|conn| {
            conn.execute(
                "INSERT INTO server_config_state(key, value, updated_at)
                 VALUES('active_endpoint', ?1, ?2)
                 ON CONFLICT(key) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at",
                rusqlite::params![new_endpoint, now],
            )?;
            Ok(())
        })?;

        let frame = json!({
            "type": "server_config_push",
            "action": "RotateServerEndpoint",
            "newEndpoint": new_endpoint,
            "timestamp": now,
        })
        .to_string();
        Ok(self.ws_hub.broadcast_all(&frame))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn contact_invite_uses_the_addressed_recipient_device_once() {
        let hub = WsHub::new();
        let (tx, mut rx) = mpsc::unbounded_channel();
        hub.register_device("recipient", "master", tx);
        let request_hub = hub.clone();
        let pending = tokio::spawn(async move {
            request_hub.confirm_contact_invite(("recipient".into(), "master".into()), "inviter").await
        });

        let frame = serde_json::from_str::<serde_json::Value>(&rx.recv().await.unwrap()).unwrap();
        let request_id = frame["requestId"].as_str().unwrap();
        assert_eq!(frame["actorPublicId"], "inviter");
        hub.resolve_contact_invite(request_id, "recipient", "master", true);
        assert!(pending.await.unwrap());
        hub.resolve_contact_invite(request_id, "recipient", "master", false);
        assert!(hub.invite_checks.lock().unwrap().is_empty());
    }
}
