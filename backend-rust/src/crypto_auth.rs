use argon2::{
    password_hash::{PasswordHash, PasswordHasher, PasswordVerifier, SaltString},
    Argon2,
};
use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};
use crypto::sign::{HybridSignature, HybridVerifyingKey, ED25519_PK_LEN, ED25519_SIG_LEN};
use ed25519_dalek::{Signature as EdSignature, Verifier as _, VerifyingKey as EdVerifyingKey};
use rand::{rngs::OsRng, RngCore};
use serde::Deserialize;
use unicode_normalization::UnicodeNormalization;

use crate::error::AppError;

const SIG_DOMAIN: &[u8] = b"anongram/sig/v1";

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct NormalizedHandle {
    pub display: String,
    pub norm: String,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SignatureDto {
    pub ed25519_hex: String,
    pub mldsa_base64: String,
}

/// Extracts `(ed25519Hex, mldsaBase64)` whether supplied nested under `signature` or flat.
pub fn resolve_signature_fields<'a>(
    nested: &'a Option<SignatureDto>,
    flat_ed: &'a Option<String>,
    flat_ml: &'a Option<String>,
) -> Result<(&'a str, &'a str), AppError> {
    if let Some(sig) = nested {
        return Ok((sig.ed25519_hex.as_str(), sig.mldsa_base64.as_str()));
    }
    match (flat_ed.as_deref(), flat_ml.as_deref()) {
        (Some(ed), Some(ml)) => Ok((ed, ml)),
        _ => Err(AppError::BadRequest("missing_signature".to_string())),
    }
}

/// Canonical auth payload signed by client keys.
pub fn build_auth_message(action: &str, public_id: &str, nonce: &str, extra: &str) -> String {
    format!("ANONGRAM_AUTH_V1|{action}|{public_id}|{nonce}|{extra}")
}

/// Reconstructs a `HybridVerifyingKey` from stored hex/base64 fields.
pub fn decode_master_vk(
    ed25519_hex: &str,
    mldsa_b64: &str,
) -> Result<HybridVerifyingKey, AppError> {
    let ed_bytes = hex::decode(ed25519_hex.trim())
        .map_err(|_| AppError::Internal("invalid_stored_master_ed25519".to_string()))?;
    let ed25519: [u8; ED25519_PK_LEN] = ed_bytes
        .try_into()
        .map_err(|_| AppError::Internal("invalid_stored_master_ed25519_len".to_string()))?;
    let mldsa = BASE64
        .decode(mldsa_b64.trim())
        .map_err(|_| AppError::Internal("invalid_stored_master_mldsa".to_string()))?;
    Ok(HybridVerifyingKey { ed25519, mldsa })
}

/// Verifies a full hybrid signature (`Ed25519` + `ML-DSA-87`) against `master_vk`
/// over `"ANONGRAM_AUTH_V1|<action>|<publicId>|<nonce>|<extra>"`.
pub fn verify_hybrid_auth_signature(
    master_vk: &HybridVerifyingKey,
    action: &str,
    public_id: &str,
    nonce: &str,
    extra: &str,
    ed25519_hex: &str,
    mldsa_b64: &str,
) -> Result<(), AppError> {
    let ed_bytes = hex::decode(ed25519_hex.trim())
        .map_err(|_| AppError::Unauthorized("invalid_ed25519_hex".to_string()))?;
    let ed25519: [u8; ED25519_SIG_LEN] = ed_bytes
        .try_into()
        .map_err(|_| AppError::Unauthorized("invalid_ed25519_sig_len".to_string()))?;
    let mldsa = BASE64
        .decode(mldsa_b64.trim())
        .map_err(|_| AppError::Unauthorized("invalid_mldsa_base64".to_string()))?;

    let sig = HybridSignature { ed25519, mldsa };
    let msg = build_auth_message(action, public_id, nonce, extra);
    master_vk
        .verify(msg.as_bytes(), &sig)
        .map_err(|_| AppError::Unauthorized("invalid_hybrid_signature".to_string()))
}

/// Verifies an Ed25519 `DeviceKey` (`device_pk_hex`) signature over
/// `"ANONGRAM_AUTH_V1|<action>|<publicId>|<nonce>|<extra>"`.
pub fn verify_device_ed25519_action(
    device_pk_hex: &str,
    action: &str,
    public_id: &str,
    nonce: &str,
    extra: &str,
    ed25519_hex: &str,
) -> Result<(), AppError> {
    let pk_bytes = hex::decode(device_pk_hex.trim())
        .map_err(|_| AppError::Unauthorized("invalid_device_pk_hex".to_string()))?;
    let pk_arr: [u8; ED25519_PK_LEN] = pk_bytes
        .try_into()
        .map_err(|_| AppError::Unauthorized("invalid_device_pk_len".to_string()))?;
    let vk = EdVerifyingKey::from_bytes(&pk_arr)
        .map_err(|_| AppError::Unauthorized("malformed_device_pk".to_string()))?;

    let sig_bytes = hex::decode(ed25519_hex.trim())
        .map_err(|_| AppError::Unauthorized("invalid_ed25519_hex".to_string()))?;
    let sig_arr: [u8; ED25519_SIG_LEN] = sig_bytes
        .try_into()
        .map_err(|_| AppError::Unauthorized("invalid_ed25519_sig_len".to_string()))?;
    let sig = EdSignature::from_bytes(&sig_arr);

    let msg = build_auth_message(action, public_id, nonce, extra);
    let mut framed = Vec::with_capacity(SIG_DOMAIN.len() + msg.len());
    framed.extend_from_slice(SIG_DOMAIN);
    framed.extend_from_slice(msg.as_bytes());

    if vk.verify_strict(&framed, &sig).is_ok() || vk.verify_strict(msg.as_bytes(), &sig).is_ok() {
        Ok(())
    } else {
        Err(AppError::Unauthorized("invalid_device_signature".to_string()))
    }
}

/// Verifies an Ed25519 `DeviceKey` (`device_pk_hex`) signature for linked-device WS auth
/// over `"ANONGRAM_AUTH_V1|ws_auth|<publicId>|<nonce>|<deviceId>"`.
pub fn verify_device_ed25519_auth(
    device_pk_hex: &str,
    public_id: &str,
    nonce: &str,
    device_id: &str,
    ed25519_hex: &str,
) -> Result<(), AppError> {
    verify_device_ed25519_action(device_pk_hex, "ws_auth", public_id, nonce, device_id, ed25519_hex)
}

/// Verifies lightweight Ed25519 request-signature headers for authenticated `GET` / proxy endpoints
/// without requiring an extra `/auth/challenge` round-trip:
/// - `X-AnonGram-PublicId`: caller's `publicId`
/// - `X-AnonGram-DeviceId`: caller's `deviceId` (or `"master"`)
/// - `X-AnonGram-Ts`: Unix timestamp in seconds (tolerance ±90s)
/// - `X-AnonGram-Sig`: Ed25519 signature hex over `"ANONGRAM_AUTH_V1|<action>|<callerPublicId>|<ts>|<target>"`
///
/// Returns `Ok(Some((caller_public_id, caller_device_id)))` when valid headers are supplied,
/// `Ok(None)` when no auth headers are present, or `Err(AppError)` if headers are present but invalid/revoked.
pub fn verify_optional_signed_read_headers(
    db: &crate::db::Db,
    headers: &axum::http::HeaderMap,
    action: &str,
    target: &str,
) -> Result<Option<(String, String)>, AppError> {
    let hdr = |name: &str| -> String {
        headers
            .get(name)
            .and_then(|v| v.to_str().ok())
            .map(str::trim)
            .unwrap_or("")
            .to_string()
    };
    let raw_pid = hdr("x-anongram-publicid");
    let raw_dev = hdr("x-anongram-deviceid");
    let raw_ts = hdr("x-anongram-ts");
    let raw_sig = hdr("x-anongram-sig");

    if raw_pid.is_empty() && raw_dev.is_empty() && raw_ts.is_empty() && raw_sig.is_empty() {
        return Ok(None);
    }
    if raw_pid.is_empty() || raw_dev.is_empty() || raw_ts.is_empty() || raw_sig.is_empty() {
        return Err(AppError::Unauthorized("incomplete_read_auth_headers".to_string()));
    }

    let caller_pid = normalize_hex_id(&raw_pid);
    let caller_dev = raw_dev.to_ascii_lowercase();
    if caller_pid.is_empty() || caller_dev.is_empty() {
        return Err(AppError::Unauthorized("invalid_read_auth_ids".to_string()));
    }

    let ts: i64 = raw_ts
        .parse()
        .map_err(|_| AppError::Unauthorized("invalid_read_auth_ts".to_string()))?;
    let now = crate::db::now_unix();
    if (now - ts).abs() > 90 {
        return Err(AppError::Unauthorized("expired_read_auth_ts".to_string()));
    }

    let meta = db
        .with_conn(|conn| crate::db::Db::get_account_status_and_keys(conn, &caller_pid))?
        .ok_or_else(|| AppError::Unauthorized("account_not_found".to_string()))?;
    if meta.status == "burned" {
        return Err(AppError::Gone("account_burned".to_string()));
    }

    // Look up active device key; allow Master key fallback for master device.
    let dev_row: Option<(String, String, i64)> = db.with_conn(|conn| {
        use rusqlite::{params, OptionalExtension};
        conn.query_row(
            "SELECT device_pk_hex, role, revoked FROM devices WHERE public_id = ?1 AND device_id = ?2",
            params![caller_pid, caller_dev],
            |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
        )
        .optional()
        .map_err(Into::into)
    })?;

    let (dev_pk, role, revoked) = match dev_row {
        Some(row) => row,
        None if caller_dev == "master" => (meta.master_ed25519_hex.clone(), "master".to_string(), 0),
        None => return Err(AppError::Unauthorized("device_not_found".to_string())),
    };
    if revoked != 0 {
        return Err(AppError::Forbidden("device_revoked".to_string()));
    }

    if verify_device_ed25519_action(&dev_pk, action, &caller_pid, &raw_ts, target, &raw_sig).is_err() {
        if role == "master" {
            verify_device_ed25519_action(
                &meta.master_ed25519_hex,
                action,
                &caller_pid,
                &raw_ts,
                target,
                &raw_sig,
            )?;
        } else {
            return Err(AppError::Unauthorized("invalid_read_signature".to_string()));
        }
    }

    Ok(Some((caller_pid, caller_dev)))
}

/// Validates that `pk_hex` is a well-formed 32-byte Ed25519 public key.
pub fn validate_ed25519_pk_hex(pk_hex: &str) -> Result<String, AppError> {
    let trimmed = pk_hex.trim().to_ascii_lowercase();
    let bytes = hex::decode(&trimmed)
        .map_err(|_| AppError::BadRequest("invalid_device_pk_hex".to_string()))?;
    let arr: [u8; ED25519_PK_LEN] = bytes
        .try_into()
        .map_err(|_| AppError::BadRequest("invalid_device_pk_len".to_string()))?;
    EdVerifyingKey::from_bytes(&arr)
        .map_err(|_| AppError::BadRequest("malformed_device_pk".to_string()))?;
    Ok(trimmed)
}

/// Hashes `liteAuthTokenHex` with Argon2id and a fresh 128-bit random salt.
pub fn hash_lite_token(token_hex: &str) -> Result<String, AppError> {
    let mut salt_bytes = [0u8; 16];
    OsRng.fill_bytes(&mut salt_bytes);
    let salt = SaltString::encode_b64(&salt_bytes)
        .map_err(|e| AppError::internal(format!("salt_encode: {e}")))?;
    let hash = Argon2::default()
        .hash_password(token_hex.as_bytes(), &salt)
        .map_err(|e| AppError::internal(format!("argon2_hash: {e}")))?
        .to_string();
    Ok(hash)
}

/// Verifies `liteAuthTokenHex` against an Argon2id PHC string.
pub fn verify_lite_token(token_hex: &str, stored_hash: &str) -> Result<bool, AppError> {
    if stored_hash.is_empty() || token_hex.is_empty() {
        return Ok(false);
    }
    let parsed = PasswordHash::new(stored_hash)
        .map_err(|e| AppError::internal(format!("argon2_parse: {e}")))?;
    Ok(Argon2::default()
        .verify_password(token_hex.as_bytes(), &parsed)
        .is_ok())
}

/// Validates and normalizes a Unicode handle:
/// - NFC normalize
/// - strip optional leading `@`
/// - reject empty, len < 2 or > 32 chars
/// - reject ANY whitespace, control, zero-width, or bidi characters
/// - allow Kyrgyz (`АкЖол_өүң`), Chinese (`匿名者`), Russian, Arabic, Latin, digits, `_`, `.`, `-`
/// - lowercase to `handle_norm`
pub fn validate_and_normalize_handle(raw: &str) -> Result<NormalizedHandle, String> {
    let nfc: String = raw.nfc().collect();
    let display = nfc.strip_prefix('@').unwrap_or(&nfc);

    if display.is_empty() {
        return Err("handle_empty".to_string());
    }

    let char_count = display.chars().count();
    if char_count < 2 {
        return Err("handle_too_short".to_string());
    }
    if char_count > 32 {
        return Err("handle_too_long".to_string());
    }

    for c in display.chars() {
        if c.is_whitespace() {
            return Err("handle_contains_whitespace".to_string());
        }
        if c.is_control() || is_invisible_or_bidi(c) {
            return Err("handle_contains_forbidden_char".to_string());
        }
        if !(c.is_alphanumeric() || matches!(c, '_' | '.' | '-')) {
            return Err("handle_invalid_character".to_string());
        }
    }

    let norm = display.to_lowercase();
    let norm_len = norm.chars().count();
    if !(2..=32).contains(&norm_len) {
        return Err("handle_invalid_normalized_length".to_string());
    }

    Ok(NormalizedHandle {
        display: display.to_string(),
        norm,
    })
}

fn is_invisible_or_bidi(c: char) -> bool {
    matches!(
        c,
        '\u{00AD}'
            | '\u{061C}'
            | '\u{200B}'..='\u{200F}'
            | '\u{202A}'..='\u{202E}'
            | '\u{2060}'..='\u{206F}'
            | '\u{FEFF}'
    )
}

/// Normalizes hex IDs (publicId, deviceId) to lowercase trimmed strings.
pub fn normalize_hex_id(raw: &str) -> String {
    raw.trim().to_ascii_lowercase()
}

/// Validates a 32-hex device-link session ID to prevent path traversal.
pub fn validate_session_id(sid: &str) -> Result<String, AppError> {
    let clean = sid.trim().to_ascii_lowercase();
    if clean.len() != 32 || !clean.chars().all(|c| c.is_ascii_hexdigit()) {
        return Err(AppError::BadRequest("invalid_session_id".to_string()));
    }
    Ok(clean)
}

/// Generates `n_bytes` cryptographically random bytes encoded as lowercase hex.
pub fn random_hex(n_bytes: usize) -> String {
    let mut buf = vec![0u8; n_bytes];
    OsRng.fill_bytes(&mut buf);
    hex::encode(buf)
}
