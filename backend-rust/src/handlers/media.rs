use axum::{
    body::Bytes,
    extract::{Path, State},
    http::{header, HeaderMap, StatusCode},
    response::IntoResponse,
    Json,
};
use rusqlite::{params, OptionalExtension};
use serde::Deserialize;
use serde_json::{json, Value};

use crate::crypto_auth::{
    normalize_hex_id, random_hex, validate_session_id, verify_device_ed25519_action,
};
use crate::db::{now_unix, Db};
use crate::error::AppError;
use crate::state::AppState;

const MAX_MEDIA_BLOB_BYTES: usize = 25 * 1024 * 1024;
const MEDIA_TTL_SECS: i64 = 24 * 3600;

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
        return Err(AppError::PayloadTooLarge("media_exceeds_25mb".to_string()));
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
/// Streams encrypted bytes directly to recipient without touching plaintext.
pub async fn download_media_blob(
    State(state): State<AppState>,
    Path(raw_blob_id): Path<String>,
) -> Result<impl IntoResponse, AppError> {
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

    let bytes = tokio::fs::read(&file_path)
        .await
        .map_err(|_| AppError::NotFound("media_file_missing".to_string()))?;

    Ok((
        StatusCode::OK,
        [(header::CONTENT_TYPE, "application/octet-stream")],
        bytes,
    ))
}

/// `POST /api/v1/media/:blobId/ack`
/// Decrements remaining recipients and immediately deletes the encrypted `.enc` file once all acked.
pub async fn ack_media_blob(
    State(state): State<AppState>,
    Path(raw_blob_id): Path<String>,
    Json(_req): Json<MediaAckRequest>,
) -> Result<Json<Value>, AppError> {
    let blob_id = validate_session_id(&raw_blob_id)?;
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
        let _ = tokio::fs::remove_file(&path).await;
        Ok(Json(json!({ "status": "deleted", "blobId": blob_id })))
    } else {
        Ok(Json(json!({ "status": "acked", "blobId": blob_id })))
    }
}
