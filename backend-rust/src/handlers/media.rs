use axum::{
    body::Bytes,
    extract::{Path, State},
    http::{header, HeaderMap, StatusCode},
    response::{IntoResponse, Response},
    Json,
};
use rusqlite::{params, OptionalExtension};
use serde::Deserialize;
use serde_json::{json, Value};
use tokio::io::{AsyncReadExt, AsyncSeekExt};

use crate::crypto_auth::{
    normalize_hex_id, random_hex, validate_session_id, verify_device_ed25519_action,
};
use crate::db::{now_unix, Db};
use crate::error::AppError;
use crate::state::AppState;

const MAX_MEDIA_BLOB_BYTES: usize = 64 * 1024 * 1024;
const MEDIA_TTL_SECS: i64 = 24 * 3600;
const MAX_MEDIA_BYTES_PER_ACCOUNT_HOUR: u64 = 300 * 1024 * 1024;
const MAX_GLOBAL_TRANSFERS_DIR_BYTES: u64 = 2 * 1024 * 1024 * 1024;

async fn dir_size_bytes(dir: &std::path::Path) -> u64 {
    let mut total = 0u64;
    if let Ok(mut rd) = tokio::fs::read_dir(dir).await {
        while let Ok(Some(entry)) = rd.next_entry().await {
            if let Ok(meta) = entry.metadata().await {
                if meta.is_file() {
                    total = total.saturating_add(meta.len());
                }
            }
        }
    }
    total
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MediaAckRequest {
    pub public_id: Option<String>,
}

fn header_str(headers: &HeaderMap, name: &str) -> String {
    headers
        .get(name)
        .and_then(|v| v.to_str().ok())
        .map(str::trim)
        .unwrap_or("")
        .to_string()
}

/// `POST /api/v1/media/upload`
/// Zero-knowledge ephemeral storage for pre-encrypted (AES-256-GCM) chat media blobs.
/// Auth headers: `X-AnonGram-PublicId`, `X-AnonGram-DeviceId`, `X-AnonGram-Nonce`,
/// `X-AnonGram-Signature` (over `media_upload|<publicId>|<nonce>|<size>:<expectedAcks>`).
pub async fn upload_media_blob(
    State(state): State<AppState>,
    headers: HeaderMap,
    body: Bytes,
) -> Result<Json<Value>, AppError> {
    if body.is_empty() {
        return Err(AppError::BadRequest("empty_media_blob".to_string()));
    }
    if body.len() > MAX_MEDIA_BLOB_BYTES {
        return Err(AppError::PayloadTooLarge("media_exceeds_64mb".to_string()));
    }

    let public_id = normalize_hex_id(&header_str(&headers, "x-anongram-publicid"));
    let device_id = normalize_hex_id(&header_str(&headers, "x-anongram-deviceid"));
    let nonce = header_str(&headers, "x-anongram-nonce");
    let sig_hex = header_str(&headers, "x-anongram-signature");
    let expected_acks: i64 = header_str(&headers, "x-anongram-expected-acks")
        .parse::<i64>()
        .unwrap_or(1)
        .clamp(1, 32);

    if public_id.is_empty() || device_id.is_empty() || nonce.is_empty() || sig_hex.is_empty() {
        return Err(AppError::Unauthorized("missing_media_auth_headers".to_string()));
    }

    let meta = state
        .db
        .with_conn(|conn| Db::get_account_status_and_keys(conn, &public_id))?
        .ok_or_else(|| AppError::NotFound("account_not_found".to_string()))?;
    if meta.status == "burned" {
        return Err(AppError::Gone("account_burned".to_string()));
    }

    let now = now_unix();
    let extra = format!("{}:{}", body.len(), expected_acks);
    state
        .db
        .consume_challenge(&nonce, &public_id, "media_upload", now)?;

    let dev: Option<(String, String, i64)> = state.db.with_conn(|conn| {
        conn.query_row(
            "SELECT device_pk_hex, role, revoked FROM devices WHERE public_id = ?1 AND device_id = ?2",
            params![public_id, device_id],
            |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
        )
        .optional()
        .map_err(Into::into)
    })?;
    let (dev_pk, role, revoked) = dev.ok_or_else(|| AppError::NotFound("device_not_found".to_string()))?;
    if revoked != 0 {
        return Err(AppError::Forbidden("device_revoked".to_string()));
    }

    if verify_device_ed25519_action(&dev_pk, "media_upload", &public_id, &nonce, &extra, &sig_hex).is_err() {
        if role == "master" {
            verify_device_ed25519_action(&meta.master_ed25519_hex, "media_upload", &public_id, &nonce, &extra, &sig_hex)?;
        } else {
            return Err(AppError::Unauthorized("invalid_device_signature".to_string()));
        }
    }

    // Per-account hourly media upload quota (300 MB/hr) + global disk cap (2 GB)
    state.rate_limiter.check_byte_quota(
        "media_bytes",
        &public_id,
        body.len() as u64,
        MAX_MEDIA_BYTES_PER_ACCOUNT_HOUR,
        3600,
    )?;
    let used_disk = dir_size_bytes(&state.transfers_dir).await;
    if used_disk.saturating_add(body.len() as u64) > MAX_GLOBAL_TRANSFERS_DIR_BYTES {
        return Err(AppError::TooManyRequests {
            message: "media_storage_temporarily_full".to_string(),
            locked_until: now + 60,
            retry_after_seconds: 60,
        });
    }

    let blob_id = random_hex(16);
    tokio::fs::create_dir_all(&state.transfers_dir)
        .await
        .map_err(|e| AppError::internal(format!("create_transfers_dir: {e}")))?;
    let file_path = state.transfers_dir.join(format!("media_{blob_id}.enc"));
    tokio::fs::write(&file_path, &body)
        .await
        .map_err(|e| AppError::internal(format!("write_media_blob: {e}")))?;

    let size_bytes = body.len() as i64;
    let expires_at = now + MEDIA_TTL_SECS;
    let path_str = file_path.to_string_lossy().to_string();

    state.db.with_conn(|conn| {
        conn.execute(
            "INSERT INTO media_blobs(blob_id, uploader_id, size_bytes, remaining_acks, file_path, created_at, expires_at)
             VALUES(?1, ?2, ?3, ?4, ?5, ?6, ?7)",
            params![blob_id, public_id, size_bytes, expected_acks, path_str, now, expires_at],
        )?;
        Ok(())
    })?;

    Ok(Json(json!({
        "blobId": blob_id,
        "sizeBytes": size_bytes,
        "expiresAt": expires_at
    })))
}

/// `GET /api/v1/media/:blobId`
/// Streams encrypted bytes directly to recipient with full HTTP `Range` (`206 Partial Content`)
/// support for real-time E2EE video/audio streaming.
pub async fn download_media_blob(
    State(state): State<AppState>,
    Path(raw_blob_id): Path<String>,
    headers: HeaderMap,
) -> Result<Response, AppError> {
    let blob_id = validate_session_id(&raw_blob_id)?;
    let now = now_unix();
    let row: Option<(String, i64)> = state.db.with_conn(|conn| {
        conn.query_row(
            "SELECT file_path, expires_at FROM media_blobs WHERE blob_id = ?1",
            params![blob_id],
            |r| Ok((r.get(0)?, r.get(1)?)),
        )
        .optional()
        .map_err(Into::into)
    })?;
    let (file_path, expires_at) = row.ok_or_else(|| AppError::NotFound("media_not_found".to_string()))?;
    if expires_at < now {
        let _ = state.db.with_conn(|conn| {
            conn.execute("DELETE FROM media_blobs WHERE blob_id = ?1", params![blob_id])?;
            Ok(())
        });
        let _ = tokio::fs::remove_file(&file_path).await;
        return Err(AppError::Gone("media_expired".to_string()));
    }

    let mut file = tokio::fs::File::open(&file_path)
        .await
        .map_err(|_| AppError::NotFound("media_file_missing".to_string()))?;
    let total_len = file
        .metadata()
        .await
        .map_err(|_| AppError::NotFound("media_file_missing".to_string()))?
        .len();

    if let Some(range_val) = headers.get(header::RANGE).and_then(|v| v.to_str().ok()) {
        if let Some((start, end)) = parse_single_byte_range(range_val, total_len) {
            let chunk_len = (end - start + 1) as usize;
            file.seek(std::io::SeekFrom::Start(start))
                .await
                .map_err(|e| AppError::internal(format!("media_seek: {e}")))?;
            let mut buf = vec![0u8; chunk_len];
            file.read_exact(&mut buf)
                .await
                .map_err(|e| AppError::internal(format!("media_read_range: {e}")))?;
            let content_range = format!("bytes {start}-{end}/{total_len}");
            return Ok((
                StatusCode::PARTIAL_CONTENT,
                [
                    (header::CONTENT_TYPE, "application/octet-stream".to_string()),
                    (header::ACCEPT_RANGES, "bytes".to_string()),
                    (header::CONTENT_RANGE, content_range),
                    (header::CONTENT_LENGTH, chunk_len.to_string()),
                ],
                buf,
            )
                .into_response());
        }
    }

    let mut bytes = Vec::with_capacity(total_len as usize);
    file.read_to_end(&mut bytes)
        .await
        .map_err(|_| AppError::NotFound("media_file_missing".to_string()))?;

    Ok((
        StatusCode::OK,
        [
            (header::CONTENT_TYPE, "application/octet-stream".to_string()),
            (header::ACCEPT_RANGES, "bytes".to_string()),
            (header::CONTENT_LENGTH, bytes.len().to_string()),
        ],
        bytes,
    )
        .into_response())
}

fn parse_single_byte_range(header_val: &str, total_len: u64) -> Option<(u64, u64)> {
    if total_len == 0 {
        return None;
    }
    let spec = header_val.trim().strip_prefix("bytes=")?;
    let first = spec.split(',').next()?.trim();
    let (s_str, e_str) = first.split_once('-')?;
    if s_str.is_empty() {
        let suffix: u64 = e_str.trim().parse().ok()?;
        if suffix == 0 {
            return None;
        }
        let start = total_len.saturating_sub(suffix);
        return Some((start, total_len - 1));
    }
    let start: u64 = s_str.trim().parse().ok()?;
    if start >= total_len {
        return None;
    }
    let end = if e_str.trim().is_empty() {
        total_len - 1
    } else {
        e_str.trim().parse::<u64>().ok()?.min(total_len - 1)
    };
    if end < start {
        return None;
    }
    Some((start, end))
}

/// `POST /api/v1/media/:blobId/ack`
/// Decrements remaining recipients (deduplicated per actor so a single client cannot drain
/// `remaining_acks` twice) and immediately deletes the encrypted `.enc` file once all acked.
pub async fn ack_media_blob(
    State(state): State<AppState>,
    Path(raw_blob_id): Path<String>,
    headers: HeaderMap,
    Json(req): Json<MediaAckRequest>,
) -> Result<Json<Value>, AppError> {
    let blob_id = validate_session_id(&raw_blob_id)?;
    let actor_key = req
        .public_id
        .as_deref()
        .map(normalize_hex_id)
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| state.rate_limiter.hash_client_ip(&headers, None));

    // Deduplicate repeated ACKs from the same recipient
    let is_duplicate = if let Ok(mut ack_map) = state.media_acks.lock() {
        let seen = ack_map.entry(blob_id.clone()).or_default();
        !seen.insert(actor_key)
    } else {
        false
    };
    if is_duplicate {
        return Ok(Json(json!({ "status": "already_acked", "blobId": blob_id })));
    }

    let deleted_path: Option<String> = state.db.with_conn(|conn| {
        let row: Option<(i64, String)> = conn
            .query_row(
                "SELECT remaining_acks, file_path FROM media_blobs WHERE blob_id = ?1",
                params![blob_id],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()?;
        let Some((remaining, path)) = row else {
            return Ok(None);
        };
        let next = remaining - 1;
        if next <= 0 {
            conn.execute("DELETE FROM media_blobs WHERE blob_id = ?1", params![blob_id])?;
            Ok(Some(path))
        } else {
            conn.execute(
                "UPDATE media_blobs SET remaining_acks = ?1 WHERE blob_id = ?2",
                params![next, blob_id],
            )?;
            Ok(None)
        }
    })?;

    if let Some(path) = deleted_path {
        if let Ok(mut ack_map) = state.media_acks.lock() {
            ack_map.remove(&blob_id);
        }
        let _ = tokio::fs::remove_file(&path).await;
        Ok(Json(json!({ "status": "deleted", "blobId": blob_id })))
    } else {
        Ok(Json(json!({ "status": "acked", "blobId": blob_id })))
    }
}
