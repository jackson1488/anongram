use axum::{
    body::{Body, Bytes},
    extract::{Path, Request, State},
    http::{header, HeaderMap, StatusCode},
    response::{IntoResponse, Response},
    Json,
};
use futures_util::{stream, StreamExt};
use rusqlite::{params, OptionalExtension};
use serde::Deserialize;
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use tokio::io::{AsyncReadExt, AsyncSeekExt, AsyncWriteExt, BufWriter};

use crate::crypto_auth::{
    normalize_hex_id, random_hex, validate_session_id, verify_device_ed25519_action,
};
use crate::db::{now_unix, Db};
use crate::error::AppError;
use crate::state::AppState;

const MAX_MEDIA_BLOB_BYTES: u64 = 1024 * 1024 * 1024;
const MEDIA_TTL_SECS: i64 = 24 * 3600;
const MAX_MEDIA_BYTES_PER_ACCOUNT_HOUR: u64 = 4 * 1024 * 1024 * 1024;
const MAX_GLOBAL_TRANSFERS_DIR_BYTES: u64 = 16 * 1024 * 1024 * 1024;
const STREAM_IO_CHUNK_BYTES: usize = 64 * 1024;
const RESUMABLE_CHUNK_SIZE: u64 = 4 * 1024 * 1024;

fn sha256_hex(input: &str) -> String {
    let mut h = Sha256::new();
    h.update(input.as_bytes());
    hex::encode(h.finalize())
}

fn ct_eq_hex(a: &str, b: &str) -> bool {
    let ab = a.as_bytes();
    let bb = b.as_bytes();
    if ab.len() != bb.len() {
        return false;
    }
    ab.iter()
        .zip(bb.iter())
        .fold(0u8, |acc, (x, y)| acc | (x ^ y))
        == 0
}

struct MediaSenderContext {
    public_id: String,
    device_id: String,
    nonce: String,
    sig_hex: String,
    expected_acks: i64,
    dev_pk: String,
    role: String,
    master_ed25519_hex: String,
}

async fn load_and_check_sender(
    state: &AppState,
    headers: &HeaderMap,
) -> Result<MediaSenderContext, AppError> {
    let public_id = normalize_hex_id(&header_str(headers, "x-anongram-publicid"));
    let device_id = normalize_hex_id(&header_str(headers, "x-anongram-deviceid"));
    let nonce = header_str(headers, "x-anongram-nonce");
    let sig_hex = header_str(headers, "x-anongram-signature");
    let expected_acks: i64 = header_str(headers, "x-anongram-expected-acks")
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

    let dev: Option<(String, String, i64)> = state.db.with_conn(|conn| {
        conn.query_row(
            "SELECT device_pk_hex, role, revoked FROM devices WHERE public_id = ?1 AND device_id = ?2",
            params![public_id, device_id],
            |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
        )
        .optional()
        .map_err(Into::into)
    })?;
    let (dev_pk, role, revoked) =
        dev.ok_or_else(|| AppError::NotFound("device_not_found".to_string()))?;
    if revoked != 0 {
        return Err(AppError::Forbidden("device_revoked".to_string()));
    }

    Ok(MediaSenderContext {
        public_id,
        device_id,
        nonce,
        sig_hex,
        expected_acks,
        dev_pk,
        role,
        master_ed25519_hex: meta.master_ed25519_hex,
    })
}

async fn verify_and_reserve_media_quota(
    state: &AppState,
    ctx: &MediaSenderContext,
    action: &str,
    size: u64,
    now: i64,
) -> Result<(), AppError> {
    let extra = format!("{size}:{}", ctx.expected_acks);
    state
        .db
        .consume_challenge(&ctx.nonce, &ctx.public_id, action, now)?;
    if verify_device_ed25519_action(
        &ctx.dev_pk,
        action,
        &ctx.public_id,
        &ctx.nonce,
        &extra,
        &ctx.sig_hex,
    )
    .is_err()
    {
        if ctx.role == "master" {
            verify_device_ed25519_action(
                &ctx.master_ed25519_hex,
                action,
                &ctx.public_id,
                &ctx.nonce,
                &extra,
                &ctx.sig_hex,
            )?;
        } else {
            return Err(AppError::Unauthorized("invalid_device_signature".to_string()));
        }
    }
    state.rate_limiter.check_byte_quota(
        "media_bytes",
        &ctx.public_id,
        size,
        MAX_MEDIA_BYTES_PER_ACCOUNT_HOUR,
        3600,
    )?;
    let used_disk = dir_size_bytes(&state.transfers_dir).await;
    if used_disk.saturating_add(size) > MAX_GLOBAL_TRANSFERS_DIR_BYTES {
        return Err(AppError::TooManyRequests {
            message: "media_storage_temporarily_full".to_string(),
            locked_until: now + 60,
            retry_after_seconds: 60,
        });
    }
    Ok(())
}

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
/// Zero-knowledge streaming ephemeral storage for pre-encrypted (`AGST` chunked or AES-GCM) blobs.
/// Streams directly to disk in 64 KB chunks so large videos do not exhaust server RAM.
/// Auth headers: `X-AnonGram-PublicId`, `X-AnonGram-DeviceId`, `X-AnonGram-Nonce`,
/// `X-AnonGram-Signature` (over `media_upload|<publicId>|<nonce>|<size>:<expectedAcks>`).
pub async fn upload_media_blob(
    State(state): State<AppState>,
    req: Request,
) -> Result<Json<Value>, AppError> {
    let (parts, body) = req.into_parts();
    let headers = &parts.headers;

    let ctx = load_and_check_sender(&state, headers).await?;
    let declared_len: Option<u64> = headers
        .get(header::CONTENT_LENGTH)
        .and_then(|v| v.to_str().ok())
        .and_then(|s| s.trim().parse::<u64>().ok());

    if let Some(len) = declared_len {
        if len == 0 {
            return Err(AppError::BadRequest("empty_media_blob".to_string()));
        }
        if len > MAX_MEDIA_BLOB_BYTES {
            return Err(AppError::PayloadTooLarge("media_exceeds_limit".to_string()));
        }
    }

    let now = now_unix();
    if let Some(len) = declared_len {
        verify_and_reserve_media_quota(&state, &ctx, "media_upload", len, now).await?;
    }

    let blob_id = random_hex(16);
    tokio::fs::create_dir_all(&state.transfers_dir)
        .await
        .map_err(|e| AppError::internal(format!("create_transfers_dir: {e}")))?;
    let part_path = state.transfers_dir.join(format!("media_{blob_id}.part"));
    let file_path = state.transfers_dir.join(format!("media_{blob_id}.enc"));

    let out_file = tokio::fs::File::create(&part_path)
        .await
        .map_err(|e| AppError::internal(format!("create_media_part: {e}")))?;
    let mut writer = BufWriter::with_capacity(STREAM_IO_CHUNK_BYTES, out_file);
    let mut written: u64 = 0;
    let mut data_stream = body.into_data_stream();

    let stream_res: Result<(), AppError> = async {
        while let Some(chunk_res) = data_stream.next().await {
            let chunk = chunk_res.map_err(|e| AppError::BadRequest(format!("body_read_error: {e}")))?;
            written = written.saturating_add(chunk.len() as u64);
            if written > MAX_MEDIA_BLOB_BYTES {
                return Err(AppError::PayloadTooLarge("media_exceeds_limit".to_string()));
            }
            if let Some(exp) = declared_len {
                if written > exp {
                    return Err(AppError::BadRequest("content_length_mismatch".to_string()));
                }
            }
            writer
                .write_all(&chunk)
                .await
                .map_err(|e| AppError::internal(format!("write_media_chunk: {e}")))?;
        }
        writer
            .flush()
            .await
            .map_err(|e| AppError::internal(format!("flush_media_file: {e}")))?;
        Ok(())
    }
    .await;

    if let Err(err) = stream_res {
        drop(writer);
        let _ = tokio::fs::remove_file(&part_path).await;
        return Err(err);
    }
    drop(writer);

    if written == 0 {
        let _ = tokio::fs::remove_file(&part_path).await;
        return Err(AppError::BadRequest("empty_media_blob".to_string()));
    }
    if let Some(exp) = declared_len {
        if written != exp {
            let _ = tokio::fs::remove_file(&part_path).await;
            return Err(AppError::BadRequest("truncated_media_upload".to_string()));
        }
    } else if let Err(err) = verify_and_reserve_media_quota(&state, &ctx, "media_upload", written, now).await {
        let _ = tokio::fs::remove_file(&part_path).await;
        return Err(err);
    }

    if let Err(e) = tokio::fs::rename(&part_path, &file_path).await {
        let _ = tokio::fs::remove_file(&part_path).await;
        return Err(AppError::internal(format!("finalize_media_file: {e}")));
    }

    let size_bytes = written as i64;
    let expires_at = now + MEDIA_TTL_SECS;
    let path_str = file_path.to_string_lossy().to_string();

    if let Err(e) = state.db.with_conn(|conn| {
        conn.execute(
            "INSERT INTO media_blobs(blob_id, uploader_id, size_bytes, remaining_acks, file_path, created_at, expires_at)
             VALUES(?1, ?2, ?3, ?4, ?5, ?6, ?7)",
            params![blob_id, ctx.public_id, size_bytes, ctx.expected_acks, path_str, now, expires_at],
        )?;
        Ok(())
    }) {
        let _ = tokio::fs::remove_file(&file_path).await;
        return Err(e.into());
    }

    Ok(Json(json!({
        "blobId": blob_id,
        "sizeBytes": size_bytes,
        "expiresAt": expires_at
    })))
}

struct LoadedUploadSession {
    uploader_id: String,
    total_size: u64,
    expected_acks: i64,
    part_path: String,
}

fn verify_upload_session(
    state: &AppState,
    upload_id: &str,
    headers: &HeaderMap,
) -> Result<LoadedUploadSession, AppError> {
    let token = header_str(headers, "x-anongram-upload-token");
    if token.is_empty() {
        return Err(AppError::Unauthorized("missing_upload_token".to_string()));
    }
    let now = now_unix();
    let row: Option<(String, String, i64, i64, String, i64)> = state.db.with_conn(|conn| {
        conn.query_row(
            "SELECT uploader_id, token_hash, total_size, expected_acks, part_path, expires_at
             FROM media_upload_sessions WHERE upload_id = ?1",
            params![upload_id],
            |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?, r.get(4)?, r.get(5)?)),
        )
        .optional()
        .map_err(Into::into)
    })?;
    let (uploader_id, token_hash, total_size, expected_acks, part_path, expires_at) =
        row.ok_or_else(|| AppError::NotFound("upload_session_not_found".to_string()))?;
    if expires_at < now {
        let _ = state.db.with_conn(|conn| {
            conn.execute("DELETE FROM media_upload_sessions WHERE upload_id = ?1", params![upload_id])?;
            Ok(())
        });
        let _ = std::fs::remove_file(&part_path);
        return Err(AppError::Gone("upload_session_expired".to_string()));
    }
    let supplied_hash = sha256_hex(&token);
    if !ct_eq_hex(&supplied_hash, &token_hash) {
        return Err(AppError::Unauthorized("invalid_upload_token".to_string()));
    }
    Ok(LoadedUploadSession {
        uploader_id,
        total_size: total_size.max(0) as u64,
        expected_acks,
        part_path,
    })
}

/// `POST /api/v1/media/upload/init`
/// Opens a persistent resumable upload session so large encrypted media can stream in small chunks
/// and survive network interruptions without restarting from byte 0.
pub async fn init_resumable_upload(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<Value>, AppError> {
    let ctx = load_and_check_sender(&state, &headers).await?;
    let total_size: u64 = header_str(&headers, "x-anongram-total-size")
        .parse::<u64>()
        .map_err(|_| AppError::BadRequest("invalid_total_size".to_string()))?;
    if total_size == 0 {
        return Err(AppError::BadRequest("empty_media_blob".to_string()));
    }
    if total_size > MAX_MEDIA_BLOB_BYTES {
        return Err(AppError::PayloadTooLarge("media_exceeds_limit".to_string()));
    }

    let now = now_unix();
    verify_and_reserve_media_quota(&state, &ctx, "media_upload_init", total_size, now).await?;

    let upload_id = random_hex(16);
    let upload_token = random_hex(32);
    let token_hash = sha256_hex(&upload_token);

    tokio::fs::create_dir_all(&state.transfers_dir)
        .await
        .map_err(|e| AppError::internal(format!("create_transfers_dir: {e}")))?;
    let part_path = state.transfers_dir.join(format!("media_up_{upload_id}.part"));
    tokio::fs::File::create(&part_path)
        .await
        .map_err(|e| AppError::internal(format!("create_media_part: {e}")))?;

    let expires_at = now + MEDIA_TTL_SECS;
    let path_str = part_path.to_string_lossy().to_string();
    if let Err(e) = state.db.with_conn(|conn| {
        conn.execute(
            "INSERT INTO media_upload_sessions(upload_id, uploader_id, device_id, token_hash, total_size, expected_acks, part_path, created_at, expires_at)
             VALUES(?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)",
            params![
                upload_id,
                ctx.public_id,
                ctx.device_id,
                token_hash,
                total_size as i64,
                ctx.expected_acks,
                path_str,
                now,
                expires_at
            ],
        )?;
        Ok(())
    }) {
        let _ = tokio::fs::remove_file(&part_path).await;
        return Err(e.into());
    }

    Ok(Json(json!({
        "uploadId": upload_id,
        "uploadToken": upload_token,
        "chunkSize": RESUMABLE_CHUNK_SIZE,
        "uploadedBytes": 0,
        "totalSize": total_size
    })))
}

/// `GET /api/v1/media/upload/:uploadId/status`
pub async fn resumable_upload_status(
    State(state): State<AppState>,
    Path(raw_upload_id): Path<String>,
    headers: HeaderMap,
) -> Result<Json<Value>, AppError> {
    let upload_id = validate_session_id(&raw_upload_id)?;
    let sess = verify_upload_session(&state, &upload_id, &headers)?;
    let uploaded_bytes = tokio::fs::metadata(&sess.part_path)
        .await
        .map(|m| m.len())
        .unwrap_or(0);
    Ok(Json(json!({
        "uploadId": upload_id,
        "uploadedBytes": uploaded_bytes.min(sess.total_size),
        "totalSize": sess.total_size,
        "chunkSize": RESUMABLE_CHUNK_SIZE
    })))
}

/// `PUT /api/v1/media/upload/:uploadId/chunk`
/// Appends (or idempotently re-writes) an encrypted chunk at `X-AnonGram-Offset`.
pub async fn upload_resumable_chunk(
    State(state): State<AppState>,
    Path(raw_upload_id): Path<String>,
    req: Request,
) -> Result<Response, AppError> {
    let upload_id = validate_session_id(&raw_upload_id)?;
    let (parts, body) = req.into_parts();
    let sess = verify_upload_session(&state, &upload_id, &parts.headers)?;
    let offset: u64 = header_str(&parts.headers, "x-anongram-offset")
        .parse::<u64>()
        .map_err(|_| AppError::BadRequest("invalid_chunk_offset".to_string()))?;

    let current_len = tokio::fs::metadata(&sess.part_path)
        .await
        .map(|m| m.len())
        .unwrap_or(0);

    if offset > current_len || offset >= sess.total_size {
        return Ok((
            StatusCode::CONFLICT,
            Json(json!({
                "error": "offset_mismatch",
                "uploadedBytes": current_len,
                "totalSize": sess.total_size
            })),
        )
            .into_response());
    }

    let mut file = tokio::fs::OpenOptions::new()
        .write(true)
        .open(&sess.part_path)
        .await
        .map_err(|e| AppError::internal(format!("open_media_part: {e}")))?;
    file.seek(std::io::SeekFrom::Start(offset))
        .await
        .map_err(|e| AppError::internal(format!("seek_media_part: {e}")))?;

    let mut writer = BufWriter::with_capacity(STREAM_IO_CHUNK_BYTES, file);
    let mut written_chunk: u64 = 0;
    let mut data_stream = body.into_data_stream();

    while let Some(chunk_res) = data_stream.next().await {
        let chunk = chunk_res.map_err(|e| AppError::BadRequest(format!("body_read_error: {e}")))?;
        let next_pos = offset.saturating_add(written_chunk).saturating_add(chunk.len() as u64);
        if next_pos > sess.total_size {
            return Err(AppError::BadRequest("chunk_exceeds_total_size".to_string()));
        }
        writer
            .write_all(&chunk)
            .await
            .map_err(|e| AppError::internal(format!("write_media_chunk: {e}")))?;
        written_chunk = written_chunk.saturating_add(chunk.len() as u64);
    }
    writer
        .flush()
        .await
        .map_err(|e| AppError::internal(format!("flush_media_chunk: {e}")))?;

    let uploaded_bytes = current_len.max(offset.saturating_add(written_chunk));
    Ok((
        StatusCode::OK,
        Json(json!({
            "uploadId": upload_id,
            "uploadedBytes": uploaded_bytes,
            "totalSize": sess.total_size
        })),
    )
        .into_response())
}

/// `POST /api/v1/media/upload/:uploadId/finish`
pub async fn finish_resumable_upload(
    State(state): State<AppState>,
    Path(raw_upload_id): Path<String>,
    headers: HeaderMap,
) -> Result<Response, AppError> {
    let upload_id = validate_session_id(&raw_upload_id)?;
    let sess = verify_upload_session(&state, &upload_id, &headers)?;
    let current_len = tokio::fs::metadata(&sess.part_path)
        .await
        .map(|m| m.len())
        .unwrap_or(0);
    if current_len != sess.total_size {
        return Ok((
            StatusCode::CONFLICT,
            Json(json!({
                "error": "incomplete_upload",
                "uploadedBytes": current_len,
                "totalSize": sess.total_size
            })),
        )
            .into_response());
    }

    let blob_id = random_hex(16);
    let file_path = state.transfers_dir.join(format!("media_{blob_id}.enc"));
    tokio::fs::rename(&sess.part_path, &file_path)
        .await
        .map_err(|e| AppError::internal(format!("finalize_resumable_media: {e}")))?;

    let now = now_unix();
    let expires_at = now + MEDIA_TTL_SECS;
    let path_str = file_path.to_string_lossy().to_string();
    if let Err(e) = state.db.with_conn(|conn| {
        conn.execute(
            "INSERT INTO media_blobs(blob_id, uploader_id, size_bytes, remaining_acks, file_path, created_at, expires_at)
             VALUES(?1, ?2, ?3, ?4, ?5, ?6, ?7)",
            params![
                blob_id,
                sess.uploader_id,
                sess.total_size as i64,
                sess.expected_acks,
                path_str,
                now,
                expires_at
            ],
        )?;
        conn.execute(
            "DELETE FROM media_upload_sessions WHERE upload_id = ?1",
            params![upload_id],
        )?;
        Ok(())
    }) {
        let _ = tokio::fs::remove_file(&file_path).await;
        return Err(e.into());
    }

    Ok((
        StatusCode::OK,
        Json(json!({
            "blobId": blob_id,
            "sizeBytes": sess.total_size,
            "expiresAt": expires_at
        })),
    )
        .into_response())
}

fn stream_file_body(file: tokio::fs::File, remaining_len: u64) -> Body {
    let limited = file.take(remaining_len);
    let byte_stream = stream::try_unfold(limited, |mut reader| async move {
        let mut buf = vec![0u8; STREAM_IO_CHUNK_BYTES];
        let n = reader.read(&mut buf).await?;
        if n == 0 {
            Ok::<_, std::io::Error>(None)
        } else {
            buf.truncate(n);
            Ok(Some((Bytes::from(buf), reader)))
        }
    });
    Body::from_stream(byte_stream)
}

/// `GET /api/v1/media/:blobId`
/// Streams encrypted bytes directly to recipient with full HTTP `Range` (`206 Partial Content`)
/// support for real-time E2EE video/audio streaming without buffering large payloads in RAM.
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
            let chunk_len = end - start + 1;
            file.seek(std::io::SeekFrom::Start(start))
                .await
                .map_err(|e| AppError::internal(format!("media_seek: {e}")))?;
            let content_range = format!("bytes {start}-{end}/{total_len}");
            return Ok((
                StatusCode::PARTIAL_CONTENT,
                [
                    (header::CONTENT_TYPE, "application/octet-stream".to_string()),
                    (header::ACCEPT_RANGES, "bytes".to_string()),
                    (header::CONTENT_RANGE, content_range),
                    (header::CONTENT_LENGTH, chunk_len.to_string()),
                ],
                stream_file_body(file, chunk_len),
            )
                .into_response());
        }
    }

    Ok((
        StatusCode::OK,
        [
            (header::CONTENT_TYPE, "application/octet-stream".to_string()),
            (header::ACCEPT_RANGES, "bytes".to_string()),
            (header::CONTENT_LENGTH, total_len.to_string()),
        ],
        stream_file_body(file, total_len),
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
