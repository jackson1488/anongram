//! Push Commands and Encrypted Notification Decryptor.
//!
//! Handles background silent push notifications:
//! 1. Decrypts messages from contacts (Alice, Bob) on arrival in the background.
//! 2. Executes silent system commands:
//!    - RotateServerEndpoint (switches IP/Domain/Port without app update)
//!    - WakeAndSync (silent sync wake lock)
//!    - PanicWipe (emergency wipe)

use crypto::aead::{self, KEY_LEN};
use crypto::sign::{HybridSignature, HybridSigningKey, HybridVerifyingKey};
use sha2::{Digest, Sha256};
use std::{
    io::Write,
    path::{Path, PathBuf},
};
use zeroize::Zeroizing;

use crate::error::PushError;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum PushAction {
    /// Incoming encrypted message for user (e.g. from Alice/Bob)
    IncomingMessage {
        sender_id: [u8; 32],
        plaintext: Vec<u8>,
    },
    /// Silent command to rotate server network endpoint dynamically
    RotateServerEndpoint { new_endpoint: String },
    /// Wake up app background worker to pull messages from relay
    WakeAndSync,
    /// Emergency remote wipe signal (e.g. sent from master cold key)
    PanicWipe,
}

pub struct PushProcessor {
    last_nonce: u64,
    authority: Option<(HybridVerifyingKey, PathBuf)>,
}

impl Default for PushProcessor {
    fn default() -> Self {
        Self::new()
    }
}

impl PushProcessor {
    pub fn new() -> Self {
        Self {
            last_nonce: 0,
            authority: None,
        }
    }

    /// Provision once per account using its trusted master VK and private persistent directory.
    pub fn with_authority(master: HybridVerifyingKey, directory: PathBuf) -> Self {
        Self {
            last_nonce: 0,
            authority: Some((master, directory)),
        }
    }

    fn signed_bytes(session: &[u8; KEY_LEN], payload: &[u8]) -> Vec<u8> {
        let mut bytes = b"anongram/push/command/v2".to_vec();
        bytes.extend(Sha256::digest(session));
        bytes.extend(payload);
        bytes
    }

    pub fn pack_push_payload(
        session: &[u8; KEY_LEN],
        nonce: u64,
        action: &PushAction,
    ) -> Result<Vec<u8>, PushError> {
        let mut buf = Zeroizing::new(nonce.to_be_bytes().to_vec());
        match action {
            PushAction::IncomingMessage {
                sender_id,
                plaintext,
            } => {
                buf.push(1);
                buf.extend(sender_id);
                buf.extend(plaintext);
            }
            PushAction::WakeAndSync => buf.push(3),
            _ => return Err(PushError::AuthFailed),
        }
        aead::seal(session, b"anongram/push/v1", &buf).map_err(|_| PushError::Crypto)
    }

    pub fn pack_command(
        session: &[u8; KEY_LEN],
        nonce: u64,
        action: &PushAction,
        signer: &HybridSigningKey,
    ) -> Result<Vec<u8>, PushError> {
        let mut buf = nonce.to_be_bytes().to_vec();
        match action {
            PushAction::RotateServerEndpoint { new_endpoint } => {
                check_endpoint(new_endpoint)?;
                let len = u16::try_from(new_endpoint.len()).map_err(|_| PushError::Malformed)?;
                buf.push(2);
                buf.extend(len.to_be_bytes());
                buf.extend(new_endpoint.as_bytes());
            }
            PushAction::PanicWipe => buf.push(255),
            _ => return Err(PushError::Malformed),
        }
        let sig = signer.sign(&Self::signed_bytes(session, &buf));
        buf.extend(sig.ed25519);
        buf.extend(sig.mldsa);
        aead::seal(session, b"anongram/push/v1", &buf).map_err(|_| PushError::Crypto)
    }

    pub fn unpack_push_payload(
        &mut self,
        session: &[u8; KEY_LEN],
        blob: &[u8],
    ) -> Result<PushAction, PushError> {
        let plain = Zeroizing::new(
            aead::open(session, b"anongram/push/v1", blob).map_err(|_| PushError::AuthFailed)?,
        );
        if plain.len() < 9 {
            return Err(PushError::Malformed);
        }
        let nonce = u64::from_be_bytes(plain[..8].try_into().unwrap());
        let action = match plain[8] {
            1 if plain.len() >= 41 => PushAction::IncomingMessage {
                sender_id: plain[9..41].try_into().unwrap(),
                plaintext: plain[41..].to_vec(),
            },
            3 if plain.len() == 9 => PushAction::WakeAndSync,
            2 | 255 => {
                let (master, directory) = self.authority.as_ref().ok_or(PushError::AuthFailed)?;
                let end = if plain[8] == 255 {
                    9
                } else {
                    if plain.len() < 11 {
                        return Err(PushError::Malformed);
                    }
                    11 + u16::from_be_bytes([plain[9], plain[10]]) as usize
                };
                if plain.len() <= end + 64 {
                    return Err(PushError::AuthFailed);
                }
                let sig = HybridSignature {
                    ed25519: plain[end..end + 64].try_into().unwrap(),
                    mldsa: plain[end + 64..].to_vec(),
                };
                master
                    .verify(&Self::signed_bytes(session, &plain[..end]), &sig)
                    .map_err(|_| PushError::AuthFailed)?;
                let command = if plain[8] == 255 {
                    PushAction::PanicWipe
                } else {
                    let url =
                        std::str::from_utf8(&plain[11..end]).map_err(|_| PushError::Malformed)?;
                    check_endpoint(url)?;
                    PushAction::RotateServerEndpoint {
                        new_endpoint: url.into(),
                    }
                };
                advance(directory, "commands", nonce)?;
                return Ok(command);
            }
            _ => return Err(PushError::Malformed),
        };
        if nonce <= self.last_nonce {
            return Err(PushError::ReplayDetected);
        }
        if let Some((_, directory)) = &self.authority {
            advance(directory, "notifications", nonce)?;
        }
        self.last_nonce = nonce;
        Ok(action)
    }
}

fn check_endpoint(url: &str) -> Result<(), PushError> {
    if !(url.starts_with("https://") || url.starts_with("wss://"))
        || url.chars().any(char::is_whitespace)
    {
        return Err(PushError::Malformed);
    }
    network::ServerEndpoint::parse(url)?;
    Ok(())
}

// Serialize readers across processes and persist before any destructive side effect.
fn advance(dir: &Path, name: &str, nonce: u64) -> Result<(), PushError> {
    let io_err = |_| PushError::Crypto;
    let lock = std::fs::OpenOptions::new()
        .create(true)
        .truncate(false)
        .write(true)
        .open(dir.join("push.lock"))
        .map_err(io_err)?;
    fs2::FileExt::lock_exclusive(&lock).map_err(io_err)?;
    let path = dir.join(name);
    let last = match std::fs::read(&path) {
        Ok(bytes) => u64::from_be_bytes(bytes.try_into().map_err(|_| PushError::Crypto)?),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => 0,
        Err(_) => return Err(PushError::Crypto),
    };
    if nonce <= last {
        return Err(PushError::ReplayDetected);
    }
    let mut tmp = tempfile::NamedTempFile::new_in(dir).map_err(io_err)?;
    tmp.write_all(&nonce.to_be_bytes()).map_err(io_err)?;
    tmp.as_file().sync_all().map_err(io_err)?;
    tmp.persist(path).map_err(|_| PushError::Crypto)?;
    #[cfg(unix)]
    std::fs::File::open(dir)
        .and_then(|d| d.sync_all())
        .map_err(io_err)?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    const TEST_KEY: [u8; KEY_LEN] = [0x55; KEY_LEN];

    #[test]
    fn test_push_decrypt_incoming_message_from_alice() {
        let mut processor = PushProcessor::new();
        let alice_id = [0xAA; 32];
        let original_msg = b"Hello from Alice: safe rendezvous at 18:00";

        let action = PushAction::IncomingMessage {
            sender_id: alice_id,
            plaintext: original_msg.to_vec(),
        };

        let blob = PushProcessor::pack_push_payload(&TEST_KEY, 1, &action).unwrap();
        let received_action = processor.unpack_push_payload(&TEST_KEY, &blob).unwrap();

        match received_action {
            PushAction::IncomingMessage {
                sender_id,
                plaintext,
            } => {
                assert_eq!(sender_id, alice_id);
                assert_eq!(plaintext, original_msg);
            }
            _ => panic!("Expected IncomingMessage"),
        }
    }

    #[test]
    fn test_push_command_rotate_endpoint() {
        let dir = tempfile::tempdir().unwrap();
        let signer = HybridSigningKey::generate();
        let new_receiver =
            || PushProcessor::with_authority(signer.verifying_key().clone(), dir.path().into());
        let mut processor = new_receiver();
        let new_url = "https://backup-relay.anongram.net:8443/api".to_string();

        let action = PushAction::RotateServerEndpoint {
            new_endpoint: new_url.clone(),
        };

        assert!(PushProcessor::pack_push_payload(&TEST_KEY, 10, &action).is_err());
        let forged = PushProcessor::pack_command(
            &TEST_KEY,
            u64::MAX,
            &action,
            &HybridSigningKey::generate(),
        )
        .unwrap();
        assert!(processor.unpack_push_payload(&TEST_KEY, &forged).is_err());
        let blob = PushProcessor::pack_command(&TEST_KEY, 10, &action, &signer).unwrap();
        assert!(PushProcessor::new()
            .unpack_push_payload(&TEST_KEY, &blob)
            .is_err());
        let received = processor.unpack_push_payload(&TEST_KEY, &blob).unwrap();

        assert!(matches!(
            new_receiver().unpack_push_payload(&TEST_KEY, &blob),
            Err(PushError::ReplayDetected)
        ));
        assert_eq!(
            received,
            PushAction::RotateServerEndpoint {
                new_endpoint: new_url
            }
        );
    }

    #[test]
    fn test_push_replay_attack_rejected() {
        let mut processor = PushProcessor::new();
        let action = PushAction::WakeAndSync;

        let blob = PushProcessor::pack_push_payload(&TEST_KEY, 5, &action).unwrap();
        assert!(processor.unpack_push_payload(&TEST_KEY, &blob).is_ok());

        // Replay of same or older nonce must be rejected
        assert_eq!(
            processor.unpack_push_payload(&TEST_KEY, &blob).unwrap_err(),
            PushError::ReplayDetected
        );
    }
}
