use std::path::Path;
use std::sync::{Arc, Mutex};
use std::time::{SystemTime, UNIX_EPOCH};

use rusqlite::{params, Connection, OptionalExtension};

use crate::error::AppError;

/// Thread-safe SQLite WAL database handle tailored for low-RAM deployments.
#[derive(Clone)]
pub struct Db {
    conn: Arc<Mutex<Connection>>,
}

impl Db {
    /// Opens (or creates) a persistent SQLite database at `path` with WAL mode enabled.
    pub fn open(path: impl AsRef<Path>) -> Result<Self, rusqlite::Error> {
        if let Some(parent) = path.as_ref().parent() {
            if !parent.as_os_str().is_empty() {
                let _ = std::fs::create_dir_all(parent);
            }
        }
        let conn = Connection::open(path)?;
        Self::init_connection(conn)
    }

    /// Opens an isolated in-memory SQLite database (for tests).
    pub fn open_in_memory() -> Result<Self, rusqlite::Error> {
        let conn = Connection::open_in_memory()?;
        Self::init_connection(conn)
    }

    fn init_connection(conn: Connection) -> Result<Self, rusqlite::Error> {
        conn.execute_batch(
            "
            PRAGMA journal_mode = WAL;
            PRAGMA synchronous = NORMAL;
            PRAGMA busy_timeout = 5000;
            PRAGMA cache_size = -8000;
            PRAGMA temp_store = MEMORY;

            CREATE TABLE IF NOT EXISTS accounts (
                public_id TEXT PRIMARY KEY,
                master_ed25519_hex TEXT NOT NULL,
                master_mldsa_b64 TEXT NOT NULL,
                passport_version INTEGER NOT NULL,
                passport_blob_b64 TEXT NOT NULL,
                lite_recovery_verifier TEXT NOT NULL,
                lite_failed_attempts INTEGER NOT NULL DEFAULT 0,
                lite_locked_until INTEGER NOT NULL DEFAULT 0,
                status TEXT NOT NULL DEFAULT 'active',
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                burned_at INTEGER
            );
            CREATE INDEX IF NOT EXISTS idx_accounts_master_ed ON accounts(master_ed25519_hex);

            CREATE TABLE IF NOT EXISTS devices (
                public_id TEXT NOT NULL,
                device_id TEXT NOT NULL,
                device_pk_hex TEXT NOT NULL,
                device_name TEXT NOT NULL,
                role TEXT NOT NULL,
                revoked INTEGER NOT NULL DEFAULT 0,
                added_at INTEGER NOT NULL,
                last_seen_at INTEGER NOT NULL,
                PRIMARY KEY(public_id, device_id)
            );

            CREATE TABLE IF NOT EXISTS device_fcm_tokens (
                public_id TEXT NOT NULL,
                device_id TEXT NOT NULL,
                token TEXT NOT NULL UNIQUE,
                PRIMARY KEY(public_id, device_id)
            );

            CREATE TRIGGER IF NOT EXISTS device_fcm_token_on_revoke
            AFTER UPDATE OF revoked ON devices WHEN NEW.revoked <> 0
            BEGIN
                DELETE FROM device_fcm_tokens WHERE public_id = NEW.public_id AND device_id = NEW.device_id;
            END;

            CREATE TABLE IF NOT EXISTS handles (
                handle_norm TEXT PRIMARY KEY,
                handle_display TEXT NOT NULL,
                public_id TEXT NOT NULL UNIQUE,
                updated_at INTEGER NOT NULL
            );

            CREATE TABLE IF NOT EXISTS auth_challenges (
                nonce TEXT PRIMARY KEY,
                public_id TEXT NOT NULL,
                action TEXT NOT NULL,
                expires_at INTEGER NOT NULL
            );
            CREATE INDEX IF NOT EXISTS idx_challenges_expires ON auth_challenges(expires_at);

            CREATE TABLE IF NOT EXISTS device_link_sessions (
                session_id TEXT PRIMARY KEY,
                ephemeral_kem_pk_b64 TEXT NOT NULL,
                fingerprint_hex TEXT NOT NULL,
                device_name TEXT NOT NULL,
                status TEXT NOT NULL,
                public_id TEXT,
                device_id_hex TEXT,
                transfer_path TEXT,
                expires_at INTEGER NOT NULL
            );

            CREATE TABLE IF NOT EXISTS device_link_chunks (
                session_id TEXT NOT NULL,
                seq INTEGER NOT NULL,
                kind TEXT NOT NULL,
                chunk_path TEXT NOT NULL,
                is_final INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL,
                expires_at INTEGER NOT NULL,
                PRIMARY KEY(session_id, seq)
            );
            CREATE INDEX IF NOT EXISTS idx_device_link_chunks_exp ON device_link_chunks(expires_at);

            CREATE TABLE IF NOT EXISTS offline_envelopes (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                recipient_id TEXT NOT NULL,
                target_device_id TEXT NOT NULL,
                sender_id TEXT NOT NULL,
                sender_device_id TEXT NOT NULL,
                shield_level TEXT NOT NULL,
                wrapped_cek_b64 TEXT NOT NULL,
                ciphertext_b64 TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                expires_at INTEGER NOT NULL
            );
            CREATE INDEX IF NOT EXISTS idx_offline_recipient_device
                ON offline_envelopes(recipient_id, target_device_id);

            CREATE TABLE IF NOT EXISTS prekeys (
                public_id TEXT PRIMARY KEY,
                x25519_hex TEXT NOT NULL,
                mlkem_b64 TEXT NOT NULL,
                signature_ed25519_hex TEXT NOT NULL,
                signature_mldsa_b64 TEXT NOT NULL,
                updated_at INTEGER NOT NULL
            );

            CREATE TABLE IF NOT EXISTS push_tokens (
                public_id TEXT NOT NULL,
                device_id TEXT NOT NULL,
                platform TEXT NOT NULL,
                token TEXT NOT NULL,
                updated_at INTEGER NOT NULL,
                PRIMARY KEY(public_id, device_id)
            );

            CREATE TABLE IF NOT EXISTS server_config_state (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL,
                updated_at INTEGER NOT NULL
            );

            CREATE TABLE IF NOT EXISTS media_blobs (
                blob_id TEXT PRIMARY KEY,
                uploader_id TEXT NOT NULL,
                size_bytes INTEGER NOT NULL,
                remaining_acks INTEGER NOT NULL DEFAULT 1,
                file_path TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                expires_at INTEGER NOT NULL
            );
            CREATE INDEX IF NOT EXISTS idx_media_blobs_expires ON media_blobs(expires_at);

            CREATE TABLE IF NOT EXISTS media_upload_sessions (
                upload_id TEXT PRIMARY KEY,
                uploader_id TEXT NOT NULL,
                device_id TEXT NOT NULL,
                token_hash TEXT NOT NULL,
                total_size INTEGER NOT NULL,
                expected_acks INTEGER NOT NULL DEFAULT 1,
                part_path TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                expires_at INTEGER NOT NULL
            );
            CREATE INDEX IF NOT EXISTS idx_media_upload_sessions_expires ON media_upload_sessions(expires_at);

            CREATE TABLE IF NOT EXISTS peer_acl (
                owner_id TEXT NOT NULL,
                target_id TEXT NOT NULL,
                allow_voice INTEGER NOT NULL DEFAULT 1,
                allow_video INTEGER NOT NULL DEFAULT 1,
                allow_calls INTEGER NOT NULL DEFAULT 1,
                allow_typing INTEGER NOT NULL DEFAULT 1,
                hide_last_seen INTEGER NOT NULL DEFAULT 0,
                hide_avatar INTEGER NOT NULL DEFAULT 0,
                hide_bio INTEGER NOT NULL DEFAULT 0,
                hide_birthday INTEGER NOT NULL DEFAULT 0,
                blocked INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(owner_id, target_id)
            );

            CREATE TABLE IF NOT EXISTS pending_read_receipts (
                target_id TEXT NOT NULL,
                from_id TEXT NOT NULL,
                from_master_vk_hex TEXT NOT NULL DEFAULT '',
                last_read_id TEXT NOT NULL DEFAULT '',
                read_at INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(target_id, from_id)
            );

            CREATE TABLE IF NOT EXISTS pending_group_read_receipts (
                target_id TEXT NOT NULL,
                group_id TEXT NOT NULL,
                from_id TEXT NOT NULL,
                from_master_vk_hex TEXT NOT NULL DEFAULT '',
                last_read_id TEXT NOT NULL DEFAULT '',
                read_at INTEGER NOT NULL DEFAULT 0,
                read_ids_json TEXT NOT NULL DEFAULT '[]',
                PRIMARY KEY(target_id, group_id, from_id)
            );

            CREATE TABLE IF NOT EXISTS groups (
                group_id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                description TEXT NOT NULL DEFAULT '',
                avatar_spec TEXT NOT NULL DEFAULT '',
                appearance_json TEXT NOT NULL DEFAULT '{}',
                group_type TEXT NOT NULL DEFAULT 'PRIVATE',
                public_username TEXT NOT NULL DEFAULT '',
                history_visibility TEXT NOT NULL DEFAULT 'HIDDEN',
                permissions_json TEXT NOT NULL DEFAULT '{}',
                slow_mode_seconds INTEGER NOT NULL DEFAULT 0,
                auto_delete_seconds INTEGER NOT NULL DEFAULT 0,
                reactions_mode TEXT NOT NULL DEFAULT 'ALL',
                encryption_mode TEXT NOT NULL DEFAULT 'PAIRWISE',
                delivery_devices TEXT NOT NULL DEFAULT 'LEGACY',
                epoch INTEGER NOT NULL DEFAULT 1,
                owner_id TEXT NOT NULL,
                join_approval_required INTEGER NOT NULL DEFAULT 0,
                recent_actions_public INTEGER NOT NULL DEFAULT 0,
                protect_content INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            );
            CREATE INDEX IF NOT EXISTS idx_groups_username ON groups(public_username);

            CREATE TABLE IF NOT EXISTS group_greetings (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                group_id TEXT NOT NULL,
                body TEXT NOT NULL,
                photo_spec TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL
            );
            CREATE INDEX IF NOT EXISTS idx_group_greetings_group ON group_greetings(group_id);

            CREATE TABLE IF NOT EXISTS group_members (
                group_id TEXT NOT NULL,
                public_id TEXT NOT NULL,
                display_name TEXT NOT NULL DEFAULT '',
                role TEXT NOT NULL DEFAULT 'MEMBER',
                custom_title TEXT NOT NULL DEFAULT '',
                tag_color INTEGER NOT NULL DEFAULT -1,
                is_anonymous INTEGER NOT NULL DEFAULT 0,
                admin_rights_json TEXT NOT NULL DEFAULT '{}',
                restricted_rights_json TEXT NOT NULL DEFAULT '{}',
                joined_at INTEGER NOT NULL,
                PRIMARY KEY(group_id, public_id)
            );
            CREATE INDEX IF NOT EXISTS idx_group_members_user ON group_members(public_id);

            CREATE TABLE IF NOT EXISTS group_invites (
                code TEXT PRIMARY KEY,
                group_id TEXT NOT NULL,
                created_by TEXT NOT NULL,
                label TEXT NOT NULL DEFAULT '',
                is_primary INTEGER NOT NULL DEFAULT 0,
                requires_approval INTEGER NOT NULL DEFAULT 0,
                max_uses INTEGER NOT NULL DEFAULT 0,
                uses INTEGER NOT NULL DEFAULT 0,
                expires_at INTEGER NOT NULL DEFAULT 0,
                revoked INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL
            );
            CREATE INDEX IF NOT EXISTS idx_group_invites_group ON group_invites(group_id);

            CREATE TABLE IF NOT EXISTS group_invite_uses (
                code TEXT NOT NULL,
                public_id TEXT NOT NULL,
                joined_at INTEGER NOT NULL,
                PRIMARY KEY(code, public_id)
            );
            CREATE INDEX IF NOT EXISTS idx_group_invite_uses_code ON group_invite_uses(code, joined_at DESC);

            CREATE TABLE IF NOT EXISTS group_send_receipts (
                group_id TEXT NOT NULL,
                public_id TEXT NOT NULL,
                client_message_id TEXT NOT NULL,
                accepted_at INTEGER NOT NULL,
                is_control INTEGER NOT NULL,
                PRIMARY KEY(group_id, public_id, client_message_id)
            );
            CREATE INDEX IF NOT EXISTS idx_group_send_receipts_sender_time
                ON group_send_receipts(group_id, public_id, accepted_at DESC);
            CREATE INDEX IF NOT EXISTS idx_group_send_receipts_expiry
                ON group_send_receipts(accepted_at);

            CREATE TABLE IF NOT EXISTS group_events (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                group_id TEXT NOT NULL,
                actor_id TEXT NOT NULL,
                actor_name TEXT NOT NULL DEFAULT '',
                category TEXT NOT NULL,
                event_type TEXT NOT NULL,
                summary TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL
            );
            CREATE INDEX IF NOT EXISTS idx_group_events_group_time ON group_events(group_id, created_at DESC);

            CREATE TABLE IF NOT EXISTS group_join_requests (
                group_id TEXT NOT NULL,
                public_id TEXT NOT NULL,
                display_name TEXT NOT NULL DEFAULT '',
                invite_code TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL,
                PRIMARY KEY(group_id, public_id)
            );
            ",
        )?;

        // Membership changes include invite acceptance, approved requests and account deletion.
        conn.execute_batch("
            CREATE TABLE IF NOT EXISTS group_bans (
                group_id TEXT NOT NULL, public_id TEXT NOT NULL, banned_at INTEGER NOT NULL,
                PRIMARY KEY(group_id, public_id)
            );
            CREATE TABLE IF NOT EXISTS linked_prekeys (
                public_id TEXT NOT NULL, device_id TEXT NOT NULL, pk TEXT NOT NULL,
                expires_at INTEGER NOT NULL, proof TEXT NOT NULL, PRIMARY KEY(public_id,device_id)
            );
            CREATE TRIGGER IF NOT EXISTS remove_linked_key AFTER DELETE ON devices
            BEGIN DELETE FROM linked_prekeys WHERE public_id=OLD.public_id AND device_id=OLD.device_id; END;
            CREATE TRIGGER IF NOT EXISTS rotate_on_join AFTER INSERT ON group_members
            BEGIN UPDATE groups SET epoch = epoch + 1 WHERE group_id = NEW.group_id; END;
            CREATE TRIGGER IF NOT EXISTS rotate_on_leave AFTER DELETE ON group_members
            BEGIN UPDATE groups SET epoch = epoch + 1 WHERE group_id = OLD.group_id; END;
        ")?;
        // Idempotent column migrations for existing production databases
        let migrations = [
            "ALTER TABLE group_bans ADD COLUMN avatar_spec TEXT",
            "ALTER TABLE group_events ADD COLUMN changes_json TEXT NOT NULL DEFAULT '[]'",
            "ALTER TABLE group_bans ADD COLUMN restricted_rights_json TEXT NOT NULL DEFAULT '{}'",
            "ALTER TABLE groups ADD COLUMN hide_members INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE group_greetings ADD COLUMN entries_json TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE group_members ADD COLUMN appointed_by TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE groups ADD COLUMN greeting_id INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE group_members ADD COLUMN join_greeting_id INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE groups ADD COLUMN hidden_chat_events_json TEXT NOT NULL DEFAULT '[]'",
            "ALTER TABLE prekeys ADD COLUMN expires_at INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE accounts ADD COLUMN session_auto_terminate_secs INTEGER NOT NULL DEFAULT 15552000",
            "ALTER TABLE accounts ADD COLUMN avatar_spec TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE accounts ADD COLUMN avatar_updated_at INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE accounts ADD COLUMN avatars_json TEXT NOT NULL DEFAULT '[]'",
            "ALTER TABLE accounts ADD COLUMN profile_appearance_json TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE accounts ADD COLUMN inactivity_ttl_secs INTEGER NOT NULL DEFAULT 31536000",
            "ALTER TABLE accounts ADD COLUMN last_active_at INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE accounts ADD COLUMN display_name TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE accounts ADD COLUMN bio TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE accounts ADD COLUMN birthday TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE accounts ADD COLUMN hide_last_seen INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE accounts ADD COLUMN hide_avatar INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE accounts ADD COLUMN hide_bio INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE accounts ADD COLUMN hide_birthday INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE accounts ADD COLUMN allow_voice INTEGER NOT NULL DEFAULT 1",
            "ALTER TABLE accounts ADD COLUMN allow_video INTEGER NOT NULL DEFAULT 1",
            "ALTER TABLE accounts ADD COLUMN allow_calls INTEGER NOT NULL DEFAULT 1",
            "ALTER TABLE accounts ADD COLUMN allow_typing INTEGER NOT NULL DEFAULT 1",
            "ALTER TABLE accounts ADD COLUMN invite_policy TEXT NOT NULL DEFAULT 'EVERYBODY'",
            "ALTER TABLE groups ADD COLUMN join_approval_required INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE devices ADD COLUMN platform TEXT NOT NULL DEFAULT 'android'",
            "ALTER TABLE devices ADD COLUMN app_version TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE devices ADD COLUMN accept_secret_chats INTEGER NOT NULL DEFAULT 1",
            "ALTER TABLE devices ADD COLUMN accept_calls INTEGER NOT NULL DEFAULT 1",
            "ALTER TABLE device_link_sessions ADD COLUMN platform TEXT NOT NULL DEFAULT 'desktop'",
            "ALTER TABLE device_link_sessions ADD COLUMN app_version TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE offline_envelopes ADD COLUMN client_msg_tag TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE offline_envelopes ADD COLUMN chat_tag TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE offline_envelopes ADD COLUMN client_msg_id TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE offline_envelopes ADD COLUMN group_id TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE offline_envelopes ADD COLUMN group_epoch INTEGER",
            "ALTER TABLE offline_envelopes ADD COLUMN push_preview TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE device_fcm_tokens ADD COLUMN suppression TEXT NOT NULL DEFAULT '{}'",
            "ALTER TABLE device_fcm_tokens ADD COLUMN preview_key TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE device_fcm_tokens ADD COLUMN preview_format INTEGER NOT NULL DEFAULT 1",
            "ALTER TABLE devices ADD COLUMN can_send INTEGER NOT NULL DEFAULT 1",
            "ALTER TABLE devices ADD COLUMN can_delete_everyone INTEGER NOT NULL DEFAULT 1",
            "ALTER TABLE devices ADD COLUMN can_manage_devices INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE devices ADD COLUMN can_manage_explicit INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE devices ADD COLUMN added_by_device_id TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE devices ADD COLUMN revoked_at INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE devices ADD COLUMN policy_json TEXT NOT NULL DEFAULT '{}'",
            "ALTER TABLE devices ADD COLUMN session_expires_at INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE pending_read_receipts ADD COLUMN read_ids_json TEXT NOT NULL DEFAULT '[]'",
            "ALTER TABLE group_members ADD COLUMN tag_color INTEGER NOT NULL DEFAULT -1",
            "ALTER TABLE group_invites ADD COLUMN is_primary INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE group_join_requests ADD COLUMN invite_code TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE groups ADD COLUMN recent_actions_public INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE groups ADD COLUMN protect_content INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE groups ADD COLUMN delivery_devices TEXT NOT NULL DEFAULT 'LEGACY'",
        ];
        for sql in migrations {
            let _ = conn.execute_batch(sql);
        }
        // In explicit modes, a changed device set invalidates previously distributed group sender keys.
        conn.execute_batch("
            CREATE INDEX IF NOT EXISTS idx_offline_group_recipient_device
                ON offline_envelopes(group_id, recipient_id, target_device_id) WHERE group_id != '';
            CREATE INDEX IF NOT EXISTS idx_offline_group_recipient
                ON offline_envelopes(recipient_id, target_device_id) WHERE group_id != '';
            CREATE TRIGGER IF NOT EXISTS drop_group_queue_on_member_leave AFTER DELETE ON group_members
            BEGIN
                DELETE FROM offline_envelopes WHERE group_id = OLD.group_id AND recipient_id = OLD.public_id;
            END;
            CREATE TRIGGER IF NOT EXISTS rotate_on_group_role_change AFTER UPDATE OF role ON group_members
            WHEN OLD.role != NEW.role
            BEGIN
                UPDATE groups SET epoch = epoch + 1 WHERE group_id = NEW.group_id;
            END;
            CREATE TRIGGER IF NOT EXISTS drop_group_queue_on_device_change
            AFTER UPDATE OF revoked, device_pk_hex, role ON devices
            WHEN NEW.revoked != OLD.revoked OR NEW.device_pk_hex != OLD.device_pk_hex OR NEW.role != OLD.role
            BEGIN
                DELETE FROM offline_envelopes
                WHERE group_id != '' AND recipient_id = OLD.public_id AND target_device_id = OLD.device_id
                AND (NEW.revoked != OLD.revoked OR NEW.device_pk_hex != OLD.device_pk_hex
                    OR (NEW.role != 'master' AND group_id IN (SELECT group_id FROM groups WHERE delivery_devices = 'MASTER_ONLY')));
            END;
            CREATE TRIGGER IF NOT EXISTS drop_group_queue_on_device_removal AFTER DELETE ON devices
            BEGIN
                DELETE FROM offline_envelopes
                WHERE group_id != '' AND recipient_id = OLD.public_id AND target_device_id = OLD.device_id;
            END;
            CREATE TRIGGER IF NOT EXISTS drop_group_queue_on_delivery_narrowing AFTER UPDATE OF delivery_devices ON groups
            WHEN NEW.delivery_devices = 'MASTER_ONLY' AND OLD.delivery_devices != 'MASTER_ONLY'
            BEGIN
                DELETE FROM offline_envelopes WHERE group_id = NEW.group_id AND NOT EXISTS (
                    SELECT 1 FROM devices d WHERE d.public_id = offline_envelopes.recipient_id
                    AND d.device_id = offline_envelopes.target_device_id AND d.revoked = 0 AND d.role = 'master'
                );
            END;
            CREATE TRIGGER IF NOT EXISTS drop_group_queue_on_group_removal AFTER DELETE ON groups
            BEGIN
                DELETE FROM offline_envelopes WHERE group_id = OLD.group_id;
            END;
            CREATE TABLE IF NOT EXISTS group_roster_checkpoints (
                group_id TEXT NOT NULL,
                epoch INTEGER NOT NULL,
                owner_id TEXT NOT NULL,
                digest TEXT NOT NULL,
                proof_json TEXT NOT NULL,
                body_json TEXT NOT NULL DEFAULT '',
                PRIMARY KEY(group_id, epoch)
            );
            CREATE TABLE IF NOT EXISTS group_roster_devices (
                group_id TEXT NOT NULL,
                epoch INTEGER NOT NULL,
                public_id TEXT NOT NULL,
                device_id TEXT NOT NULL,
                device_key TEXT NOT NULL,
                PRIMARY KEY(group_id, epoch, public_id, device_id)
            );
            CREATE TRIGGER IF NOT EXISTS explicit_group_rotate_device_insert AFTER INSERT ON devices
            WHEN NEW.revoked = 0
            BEGIN
                UPDATE groups SET epoch = epoch + 1
                WHERE delivery_devices != 'LEGACY' AND (delivery_devices = 'ALL' OR NEW.role = 'master')
                AND group_id IN (SELECT group_id FROM group_members WHERE public_id = NEW.public_id);
            END;
            CREATE TRIGGER IF NOT EXISTS explicit_group_rotate_device_update AFTER UPDATE OF revoked, device_pk_hex, role ON devices
            WHEN (NEW.revoked != OLD.revoked OR NEW.device_pk_hex != OLD.device_pk_hex OR NEW.role != OLD.role)
            BEGIN
                UPDATE groups SET epoch = epoch + 1
                WHERE delivery_devices != 'LEGACY'
                AND (delivery_devices = 'ALL' OR NEW.role = 'master' OR OLD.role = 'master')
                AND group_id IN (SELECT group_id FROM group_members WHERE public_id = NEW.public_id);
            END;
            CREATE TRIGGER IF NOT EXISTS explicit_group_rotate_device_delete AFTER DELETE ON devices
            WHEN OLD.revoked = 0
            BEGIN
                UPDATE groups SET epoch = epoch + 1
                WHERE delivery_devices != 'LEGACY' AND (delivery_devices = 'ALL' OR OLD.role = 'master')
                AND group_id IN (SELECT group_id FROM group_members WHERE public_id = OLD.public_id);
            END;
        ")?;
        let _ = conn.execute_batch("ALTER TABLE group_roster_checkpoints ADD COLUMN body_json TEXT NOT NULL DEFAULT ''");

        // Гарантируем, что у всех не-мастер устройств без явного разрешения Master право подключения ВЫКЛ,
        // а нулевые временные метки added_at / revoked_at восстановлены для точного таймера сеансов.
        let _ = conn.execute_batch(
            "UPDATE devices SET can_manage_devices = 0 WHERE LOWER(role) != 'master' AND can_manage_explicit = 0;
             UPDATE devices SET added_at = last_seen_at WHERE added_at = 0 AND last_seen_at > 0;
             UPDATE devices SET revoked_at = last_seen_at WHERE revoked = 1 AND revoked_at = 0 AND last_seen_at > 0;
             UPDATE group_invites SET is_primary = 1 WHERE label = 'primary' AND revoked = 0;",
        );

        Ok(Self {
            conn: Arc::new(Mutex::new(conn)),
        })
    }

    /// Executes a synchronous closure with exclusive access to the SQLite connection.
    pub fn with_conn<F, T>(&self, f: F) -> Result<T, AppError>
    where
        F: FnOnce(&mut Connection) -> Result<T, AppError>,
    {
        let mut guard = self
            .conn
            .lock()
            .map_err(|_| AppError::Internal("db_mutex_poisoned".to_string()))?;
        f(&mut guard)
    }

    /// Atomically verifies and consumes a single-use challenge nonce.
    pub fn consume_challenge(
        &self,
        nonce: &str,
        public_id: &str,
        action: &str,
        now: i64,
    ) -> Result<(), AppError> {
        if nonce.trim().is_empty() {
            return Err(AppError::Unauthorized("missing_nonce".to_string()));
        }
        self.with_conn(|conn| {
            let deleted = conn.execute(
                "DELETE FROM auth_challenges
                 WHERE nonce = ?1 AND public_id = ?2 AND action = ?3 AND expires_at >= ?4",
                params![nonce, public_id, action, now],
            )?;
            if deleted == 0 {
                return Err(AppError::Unauthorized(
                    "invalid_or_expired_challenge".to_string(),
                ));
            }
            Ok(())
        })
    }

    /// Removes expired challenges, offline envelopes, and expired link sessions (returning transfer paths to unlink).
    pub fn cleanup_expired(&self, now: i64) -> Result<(usize, Vec<String>, usize), AppError> {
        self.with_conn(|conn| {
            let challenges = conn.execute(
                "DELETE FROM auth_challenges WHERE expires_at < ?1",
                params![now],
            )?;

            let mut stmt = conn.prepare(
                "SELECT session_id, transfer_path FROM device_link_sessions WHERE expires_at < ?1",
            )?;
            let expired_sessions: Vec<(String, Option<String>)> = stmt
                .query_map(params![now], |row| Ok((row.get(0)?, row.get(1)?)))?
                .collect::<Result<Vec<_>, _>>()?;
            drop(stmt);

            let mut paths = Vec::new();
            let mut chunk_stmt =
                conn.prepare("SELECT chunk_path FROM device_link_chunks WHERE expires_at < ?1")?;
            let expired_chunks: Vec<String> = chunk_stmt
                .query_map(params![now], |row| row.get(0))?
                .collect::<Result<Vec<_>, _>>()?;
            drop(chunk_stmt);
            for cp in expired_chunks {
                if !cp.is_empty() {
                    paths.push(cp);
                }
            }
            let _ = conn.execute(
                "DELETE FROM device_link_chunks WHERE expires_at < ?1",
                params![now],
            );

            for (sid, path_opt) in &expired_sessions {
                if let Some(p) = path_opt {
                    if !p.is_empty() {
                        paths.push(p.clone());
                    }
                }
                conn.execute(
                    "DELETE FROM device_link_sessions WHERE session_id = ?1",
                    params![sid],
                )?;
            }

            let mut media_stmt = conn.prepare(
                "SELECT file_path FROM media_blobs WHERE expires_at < ?1 OR remaining_acks <= 0",
            )?;
            let expired_media: Vec<String> = media_stmt
                .query_map(params![now], |row| row.get(0))?
                .collect::<Result<Vec<_>, _>>()?;
            drop(media_stmt);
            for mp in expired_media {
                if !mp.is_empty() {
                    paths.push(mp);
                }
            }
            let _ = conn.execute(
                "DELETE FROM media_blobs WHERE expires_at < ?1 OR remaining_acks <= 0",
                params![now],
            );

            let mut up_stmt =
                conn.prepare("SELECT part_path FROM media_upload_sessions WHERE expires_at < ?1")?;
            let expired_parts: Vec<String> = up_stmt
                .query_map(params![now], |row| row.get(0))?
                .collect::<Result<Vec<_>, _>>()?;
            drop(up_stmt);
            for up in expired_parts {
                if !up.is_empty() {
                    paths.push(up);
                }
            }
            let _ = conn.execute(
                "DELETE FROM media_upload_sessions WHERE expires_at < ?1",
                params![now],
            );

            // Auto-terminate linked devices inactive longer than the account's configured TTL
            let _ = conn.execute(
                "UPDATE devices
                 SET revoked = 1,
                     revoked_at = CASE WHEN revoked_at > 0 THEN revoked_at ELSE ?1 END
                 WHERE revoked = 0
                   AND role != 'master'
                   AND EXISTS (
                       SELECT 1 FROM accounts a
                       WHERE a.public_id = devices.public_id
                         AND a.session_auto_terminate_secs > 0
                         AND (?1 - devices.last_seen_at) > a.session_auto_terminate_secs
                   )",
                params![now],
            );

            // Active devices retain queued offline_envelopes indefinitely until explicitly ACKed.
            // Only purge envelopes belonging to revoked/terminated devices or burned accounts.
            let envelopes = conn.execute(
                "DELETE FROM offline_envelopes
                 WHERE EXISTS (
                     SELECT 1 FROM devices d
                     WHERE d.public_id = offline_envelopes.recipient_id
                       AND d.device_id = offline_envelopes.target_device_id
                       AND d.revoked = 1
                 )",
                [],
            )?;

            conn.execute(
                "DELETE FROM group_send_receipts WHERE accepted_at < ?1",
                params![now - 7 * 86400],
            )?;

            // Auto-burn accounts inactive longer than their configured inactivity_ttl_secs
            let mut stale_stmt = conn.prepare(
                "SELECT public_id FROM accounts
                 WHERE status = 'active'
                   AND inactivity_ttl_secs > 0
                   AND last_active_at > 0
                   AND (?1 - last_active_at) > inactivity_ttl_secs",
            )?;
            let stale_accounts: Vec<String> = stale_stmt
                .query_map(params![now], |r| r.get(0))?
                .collect::<Result<Vec<_>, _>>()?;
            drop(stale_stmt);
            for pid in stale_accounts {
                let _ = conn.execute(
                    "UPDATE accounts
                     SET status = 'burned',
                         passport_blob_b64 = '',
                         lite_recovery_verifier = '',
                         avatar_spec = '',
                         avatars_json = '[]',
                         profile_appearance_json = '',
                         display_name = '',
                         bio = '',
                         birthday = '',
                         burned_at = ?1,
                         updated_at = ?1
                     WHERE public_id = ?2",
                    params![now, pid],
                );
                let _ = conn.execute("DELETE FROM handles WHERE public_id = ?1", params![pid]);
                let _ = conn.execute("DELETE FROM devices WHERE public_id = ?1", params![pid]);
                let _ = conn.execute("DELETE FROM prekeys WHERE public_id = ?1", params![pid]);
                let _ = conn.execute(
                    "DELETE FROM offline_envelopes WHERE recipient_id = ?1 OR sender_id = ?1",
                    params![pid],
                );
                let _ = conn.execute("DELETE FROM push_tokens WHERE public_id = ?1", params![pid]);
                let _ = conn.execute("DELETE FROM device_fcm_tokens WHERE public_id = ?1", params![pid]);
                let _ = conn.execute(
                    "DELETE FROM auth_challenges WHERE public_id = ?1",
                    params![pid],
                );
            }

            Ok((challenges, paths, envelopes))
        })
    }

    /// Helper to get an account row by `public_id`.
    pub fn get_account_status_and_keys(
        conn: &Connection,
        public_id: &str,
    ) -> Result<Option<AccountMeta>, AppError> {
        let row = conn
            .query_row(
                "SELECT public_id, master_ed25519_hex, master_mldsa_b64, passport_version, status
                 FROM accounts WHERE public_id = ?1",
                params![public_id],
                |r| {
                    Ok(AccountMeta {
                        public_id: r.get(0)?,
                        master_ed25519_hex: r.get(1)?,
                        master_mldsa_b64: r.get(2)?,
                        passport_version: r.get(3)?,
                        status: r.get(4)?,
                    })
                },
            )
            .optional()?;
        Ok(row)
    }
}

/// Minimal account metadata needed for auth & passport checks.
#[derive(Debug, Clone)]
pub struct AccountMeta {
    pub public_id: String,
    pub master_ed25519_hex: String,
    pub master_mldsa_b64: String,
    pub passport_version: i64,
    pub status: String,
}

/// Current Unix timestamp in seconds.
pub fn now_unix() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn relay_reconnect_returns_offline_messages_across_complete_roster_epochs() {
        let db = Db::open_in_memory().unwrap();
        let dir = tempfile::tempdir().unwrap();
        let state = crate::state::AppState::new(db.clone(), dir.path());
        db.with_conn(|conn| {
            conn.execute_batch("\
                INSERT INTO groups (group_id, title, owner_id, created_at, updated_at, delivery_devices)
                    VALUES ('group', 'Example', 'owner', 1, 1, 'ALL');
                INSERT INTO group_members (group_id, public_id, role, joined_at) VALUES
                    ('group', 'owner', 'OWNER', 1), ('group', 'retained', 'MEMBER', 1), ('group', 'returning', 'MEMBER', 1);
                INSERT INTO devices (public_id, device_id, device_pk_hex, device_name, role, added_at, last_seen_at) VALUES
                    ('retained', 'primary', 'retained-key', 'Retained', 'master', 1, 1),
                    ('returning', 'primary', 'returning-key', 'Returning', 'master', 1, 1),
                    ('newcomer', 'primary', 'new-key', 'New', 'master', 1, 1);")?;

            let checkpoint = |label: &str| -> rusqlite::Result<()> {
                conn.execute("INSERT INTO group_roster_checkpoints(group_id, epoch, owner_id, digest, proof_json)
                    SELECT group_id, epoch, owner_id, ?1, '{}' FROM groups", [label])?;
                conn.execute("INSERT INTO group_roster_devices(group_id, epoch, public_id, device_id, device_key)
                    SELECT g.group_id, g.epoch, d.public_id, d.device_id, d.device_pk_hex
                    FROM groups g JOIN group_members m ON m.group_id = g.group_id
                    JOIN devices d ON d.public_id = m.public_id WHERE d.revoked = 0", [])?;
                conn.execute("INSERT INTO offline_envelopes (recipient_id, target_device_id, sender_id, sender_device_id,
                    shield_level, wrapped_cek_b64, ciphertext_b64, created_at, expires_at, group_id, group_epoch, client_msg_id)
                    SELECT public_id, device_id, 'owner', 'primary', 'pq_v2_pairwise', 'wrap', 'cipher', ?1, ?2, rd.group_id, rd.epoch, ?3
                    FROM group_roster_devices rd JOIN groups g ON g.group_id = rd.group_id AND g.epoch = rd.epoch",
                    params![now_unix(), now_unix() + 60, label])?;
                Ok(())
            };
            checkpoint("initial")?;
            conn.execute("DELETE FROM group_members WHERE group_id = 'group' AND public_id = 'returning'", [])?;
            checkpoint("after-removal")?;
            conn.execute("INSERT INTO group_members (group_id, public_id, role, joined_at) VALUES ('group', 'returning', 'MEMBER', 2)", [])?;
            checkpoint("after-return")?;
            conn.execute("INSERT INTO group_members (group_id, public_id, role, joined_at) VALUES ('group', 'newcomer', 'MEMBER', 3)", [])?;
            checkpoint("after-invite")?;
            Ok(())
        }).unwrap();
        let pull = |account: &str| {
            crate::handlers::ws::fetch_offline_envelopes(&state, account, "primary", None, None)
                .iter().map(|frame| frame["clientMsgId"].as_str().unwrap().to_owned()).collect::<Vec<_>>()
        };
        assert_eq!(pull("retained"), ["initial", "after-removal", "after-return", "after-invite"]);
        assert_eq!(pull("returning"), ["after-return", "after-invite"]);
        assert_eq!(pull("newcomer"), ["after-invite"]);
    }

    #[test]
    fn old_group_queue_is_kept_only_for_continuously_authorized_devices() {
        let db = Db::open_in_memory().unwrap();
        db.with_conn(|conn| {
            conn.execute_batch("\
                INSERT INTO groups (group_id, title, owner_id, created_at, updated_at, delivery_devices)
                    VALUES ('group', 'Example', 'owner', 1, 1, 'ALL');
                INSERT INTO group_members (group_id, public_id, role, joined_at) VALUES
                    ('group', 'owner', 'OWNER', 1), ('group', 'retained', 'MEMBER', 1),
                    ('group', 'returning', 'MEMBER', 1);
                INSERT INTO devices (public_id, device_id, device_pk_hex, device_name, role, added_at, last_seen_at) VALUES
                    ('retained', 'primary', 'primary-key', 'Primary', 'master', 1, 1),
                    ('retained', 'linked', 'linked-key', 'Linked', 'linked', 1, 1),
                    ('retained', 'revoked', 'revoked-key', 'Revoked device', 'linked', 1, 1),
                    ('returning', 'primary', 'returning-key', 'Returning', 'master', 1, 1);
                INSERT INTO offline_envelopes (recipient_id, target_device_id, sender_id, sender_device_id,
                    shield_level, wrapped_cek_b64, ciphertext_b64, created_at, expires_at, group_id, group_epoch)
                    SELECT d.public_id, d.device_id, 'owner', 'primary', 'pq_v2_pairwise', 'wrap', 'cipher', 1, 50,
                        g.group_id, g.epoch FROM devices d CROSS JOIN groups g;")?;

            let original_epoch: i64 = conn.query_row("SELECT epoch FROM groups", [], |r| r.get(0))?;
            conn.execute_batch("\
                DELETE FROM group_members WHERE group_id = 'group' AND public_id = 'returning';
                INSERT INTO group_members (group_id, public_id, role, joined_at) VALUES
                    ('group', 'returning', 'MEMBER', 2), ('group', 'newcomer', 'MEMBER', 2);
                UPDATE devices SET revoked = 1 WHERE public_id = 'retained' AND device_id = 'revoked';
                UPDATE devices SET revoked = 0 WHERE public_id = 'retained' AND device_id = 'revoked';
                UPDATE groups SET delivery_devices = 'MASTER_ONLY' WHERE group_id = 'group';
                UPDATE groups SET delivery_devices = 'ALL' WHERE group_id = 'group';")?;

            let entries = conn.prepare("SELECT recipient_id, target_device_id, group_epoch FROM offline_envelopes")?
                .query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?, r.get::<_, i64>(2)?)))?
                .collect::<rusqlite::Result<Vec<_>>>()?;
            assert_eq!(entries, vec![("retained".into(), "primary".into(), original_epoch)]);
            Ok(())
        }).unwrap();
    }
}
