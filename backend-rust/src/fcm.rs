use std::{
    collections::HashSet,
    sync::{Arc, Mutex},
    time::Duration,
};

use axum::{extract::State, Json};
use base64::{
    engine::general_purpose::{STANDARD, URL_SAFE_NO_PAD},
    Engine,
};
use ring::{
    rand::SystemRandom,
    signature::{RsaKeyPair, RSA_PKCS1_SHA256},
};
use rusqlite::{params, OptionalExtension};
use serde::Deserialize;
use serde_json::{json, Value};

use crate::{
    crypto_auth::normalize_hex_id,
    db::now_unix,
    error::AppError,
    handlers::groups::{verify_group_actor, GroupAuthFields},
    state::AppState,
};

#[derive(Deserialize)]
pub(crate) struct DeviceFcmRequest {
    #[serde(flatten)]
    auth: GroupAuthFields,
    token: Option<String>,
}

pub(crate) async fn register_device(
    State(state): State<AppState>,
    Json(req): Json<DeviceFcmRequest>,
) -> Result<Json<Value>, AppError> {
    let device = normalize_hex_id(&req.auth.device_id);
    let token = req.token.as_deref().unwrap_or("");
    if device.is_empty()
        || req.token.as_ref().is_some_and(|_| {
            token.is_empty()
                || token.len() > 4096
                || !token
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || matches!(b, b':' | b'_' | b'-'))
        })
    {
        return Err(AppError::BadRequest("invalid_fcm_registration".into()));
    }
    let account = verify_group_actor(
        &state,
        &req.auth,
        "device_fcm_update",
        &format!("{device}:{token}"),
    )?;
    state.db.with_conn(|conn| {
        let tx = conn.unchecked_transaction()?;
        let eligible: bool = tx.query_row(
            "SELECT EXISTS(SELECT 1 FROM devices d JOIN accounts a USING(public_id)
             WHERE d.public_id = ?1 AND d.device_id = ?2 AND d.revoked = 0
               AND (d.role = 'master' OR d.session_expires_at = 0 OR d.session_expires_at > ?3)
               AND a.status = 'active')",
            params![account, device, now_unix()], |row| row.get(0),
        )?;
        if !eligible {
            return Err(AppError::Forbidden("device_inactive".into()));
        }
        if token.is_empty() {
            tx.execute("DELETE FROM device_fcm_tokens WHERE public_id = ?1 AND device_id = ?2",
                params![account, device])?;
        } else {
            tx.execute("DELETE FROM device_fcm_tokens WHERE token = ?1 AND (public_id <> ?2 OR device_id <> ?3)",
                params![token, account, device])?;
            tx.execute(
                "INSERT INTO device_fcm_tokens(public_id, device_id, token) VALUES (?1, ?2, ?3)
                 ON CONFLICT(public_id, device_id) DO UPDATE SET token = excluded.token",
                params![account, device, token],
            )?;
        }
        tx.commit()?;
        Ok(())
    })?;
    Ok(Json(json!({"ok": true})))
}

const TOKEN_URL: &str = "https://oauth2.googleapis.com/token";
const MAX_PENDING: usize = 1024;

#[derive(Deserialize)]
struct ServiceAccount {
    project_id: String,
    client_email: String,
    private_key: String,
}

#[derive(Deserialize)]
struct AccessToken {
    access_token: String,
    expires_in: i64,
}

pub(crate) struct FcmSender {
    account: ServiceAccount,
    key: RsaKeyPair,
    client: reqwest::Client,
    token: tokio::sync::Mutex<Option<(String, i64)>>,
    pending: Mutex<HashSet<(String, String)>>,
}

impl FcmSender {
    pub(crate) fn configured() -> Option<Arc<Self>> {
        let filename = std::env::var_os("ANONGRAM_FCM_CREDENTIALS_FILE")?;
        let sender = std::fs::read(filename)
            .ok()
            .and_then(|data| Self::from_json(&data));
        if sender.is_none() {
            tracing::warn!("FCM credentials unavailable or invalid");
        }
        sender.map(Arc::new)
    }

    fn from_json(data: &[u8]) -> Option<Self> {
        let account: ServiceAccount = serde_json::from_slice(data).ok()?;
        if account.project_id.is_empty()
            || !account
                .project_id
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || b == b'-')
        {
            return None;
        }
        let mut key_parts = account.private_key.lines();
        if key_parts.next()? != "-----BEGIN PRIVATE KEY-----" {
            return None;
        }
        let encoded: String = key_parts
            .take_while(|line| *line != "-----END PRIVATE KEY-----")
            .collect();
        let key = RsaKeyPair::from_pkcs8(&STANDARD.decode(encoded).ok()?).ok()?;
        Some(Self {
            account,
            key,
            client: reqwest::Client::builder()
                .timeout(Duration::from_secs(8))
                .build()
                .ok()?,
            token: tokio::sync::Mutex::new(None),
            pending: Mutex::new(HashSet::new()),
        })
    }

    async fn access_token(&self) -> Option<String> {
        let mut cached = self.token.lock().await;
        let now = now_unix();
        if let Some((token, _)) = cached.as_ref().filter(|(_, expires)| *expires > now + 30) {
            return Some(token.clone());
        }
        let header = URL_SAFE_NO_PAD.encode(br#"{"alg":"RS256","typ":"JWT"}"#);
        let claims = URL_SAFE_NO_PAD.encode(
            json!({
                "iss": self.account.client_email,
                "aud": TOKEN_URL,
                "scope": "https://www.googleapis.com/auth/firebase.messaging",
                "iat": now,
                "exp": now + 3600,
            })
            .to_string(),
        );
        let assertion = format!("{header}.{claims}");
        let mut signature = vec![0; self.key.public().modulus_len()];
        self.key
            .sign(
                &RSA_PKCS1_SHA256,
                &SystemRandom::new(),
                assertion.as_bytes(),
                &mut signature,
            )
            .ok()?;
        let signature = URL_SAFE_NO_PAD.encode(signature);
        let form = format!("grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer&assertion={assertion}.{signature}");
        let token = self
            .client
            .post(TOKEN_URL)
            .header(
                reqwest::header::CONTENT_TYPE,
                "application/x-www-form-urlencoded",
            )
            .body(form)
            .send()
            .await
            .ok()?
            .error_for_status()
            .ok()?
            .json::<AccessToken>()
            .await
            .ok()?;
        *cached = Some((
            token.access_token.clone(),
            now.saturating_add(token.expires_in),
        ));
        Some(token.access_token)
    }

    async fn send(&self, token: &str) -> bool {
        let Some(access_token) = self.access_token().await else {
            return false;
        };
        let endpoint = format!(
            "https://fcm.googleapis.com/v1/projects/{}/messages:send",
            self.account.project_id
        );
        // The remote transport receives only a constant signal and the installation token.
        let response = self
            .client
            .post(endpoint)
            .bearer_auth(access_token)
            .json(&json!({
                "message": {
                    "token": token,
                    "data": {"event": "inbox"},
                    "android": {"priority": "high", "ttl": "900s", "collapse_key": "inbox"}
                }
            }))
            .send()
            .await;
        let Ok(response) = response else { return false };
        if response.status() == reqwest::StatusCode::UNAUTHORIZED {
            *self.token.lock().await = None;
        }
        if response.status() != reqwest::StatusCode::NOT_FOUND {
            return false;
        }
        response
            .json::<serde_json::Value>()
            .await
            .ok()
            .and_then(|body| {
                body["error"]["details"].as_array().map(|details| {
                    details
                        .iter()
                        .any(|detail| detail["errorCode"] == "UNREGISTERED")
                })
            })
            .unwrap_or(false)
    }
}

pub(crate) fn schedule(state: &AppState, account: &str, device: &str) {
    let Some(sender) = state.fcm.as_ref() else {
        return;
    };
    let Ok(runtime) = tokio::runtime::Handle::try_current() else {
        return;
    };
    let registered = state
        .db
        .with_conn(|conn| {
            Ok(conn.query_row(
        "SELECT EXISTS(SELECT 1 FROM device_fcm_tokens WHERE public_id = ?1 AND device_id = ?2)",
        params![account, device], |row| row.get::<_, bool>(0),
    )?)
        })
        .unwrap_or(false);
    if !registered {
        return;
    }

    let target = (account.to_owned(), device.to_owned());
    {
        let Ok(mut pending) = sender.pending.lock() else {
            return;
        };
        if pending.len() >= MAX_PENDING || !pending.insert(target.clone()) {
            return;
        }
    }
    let state = state.clone();
    let sender = sender.clone();
    runtime.spawn(async move {
        // Give the primary WebSocket enough time to ACK the pending messages.
        tokio::time::sleep(Duration::from_secs(2)).await;
        let token = state.db.with_conn(|conn| Ok(conn.query_row(
            "SELECT t.token FROM device_fcm_tokens t
             JOIN devices d USING (public_id, device_id)
             JOIN accounts a USING (public_id)
             WHERE t.public_id = ?1 AND t.device_id = ?2 AND d.revoked = 0
               AND (d.role = 'master' OR d.session_expires_at = 0 OR d.session_expires_at > ?3)
               AND a.status = 'active'
               AND EXISTS (
                 SELECT 1 FROM offline_envelopes e
                 WHERE e.recipient_id = ?1 AND e.target_device_id = ?2 AND e.expires_at > ?3
                   AND e.shield_level <> 'pq_v2_group_control' AND e.client_msg_tag <> '')",
            params![target.0, target.1, now_unix()], |row| row.get::<_, String>(0),
        ).optional()?)).ok().flatten();
        if let Some(token) = token {
            if sender.send(&token).await {
                let _ = state.db.with_conn(|conn| {
                    conn.execute("DELETE FROM device_fcm_tokens WHERE public_id = ?1 AND device_id = ?2 AND token = ?3",
                        params![target.0, target.1, token])?;
                    Ok(())
                });
            }
        }
        if let Ok(mut pending) = sender.pending.lock() {
            pending.remove(&target);
        }
    });
}
