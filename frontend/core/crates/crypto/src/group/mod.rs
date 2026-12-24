//! Hybrid Group Encryption: StrictPairwise (<= 20) + Scalable Sender Keys (21-300+).
//!
//! Provides two distinct modes with adaptive transition and key erasure:
//! - `StrictPairwise`: Individual Double Ratchet per participant (max 20 members).
//! - `SenderKeys`: Signal v2 Group Protocol with single encryption for 21+ members.
//! - `Adaptive`: Automatic threshold transition at 21 members with key wiping and system chat alerts.

use std::collections::HashMap;

use crate::sign::{sign_ed25519_raw, verify_ed25519_raw};
use ed25519_dalek::SigningKey;
use hkdf::Hkdf;
use rand::{rngs::OsRng, RngCore};
use sha2::Sha256;
use zeroize::{Zeroize, Zeroizing};

use crate::aead::{self, KEY_LEN};
use crate::error::CryptoError;
use crate::ratchet::{DoubleRatchet, RatchetMessage};

pub const MAX_PAIRWISE_PARTICIPANTS: usize = 20;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum GroupMode {
    /// Up to 20 members: individual Double Ratchet per peer.
    StrictPairwise,
    /// 21 to 300+ members: 1 encryption on sender key per message.
    SenderKeys,
    /// Automatic transition at 21 members.
    Adaptive,
}

#[derive(Clone)]
pub struct SenderKeyChain {
    pub chain_id: u32,
    pub iteration: u32,
    chain_key: [u8; KEY_LEN],
    verifying_key: [u8; 32],
    signing_seed: Option<Zeroizing<[u8; 32]>>,
}

impl SenderKeyChain {
    pub fn new(chain_id: u32) -> Self {
        let mut key = [0u8; KEY_LEN];
        OsRng.fill_bytes(&mut key);
        let mut seed = Zeroizing::new([0u8; 32]);
        OsRng.fill_bytes(seed.as_mut());
        let verifying_key = SigningKey::from_bytes(&seed).verifying_key().to_bytes();
        Self {
            chain_id,
            iteration: 0,
            chain_key: key,
            verifying_key,
            signing_seed: Some(seed),
        }
    }

    /// Only the chain key and verification key travel via the authenticated pairwise channel.
    pub fn receiving_chain(&self) -> Self {
        Self {
            chain_id: self.chain_id,
            iteration: self.iteration,
            chain_key: self.chain_key,
            verifying_key: self.verifying_key,
            signing_seed: None,
        }
    }

    fn ratchet_step(&mut self) -> Result<(u32, Zeroizing<[u8; KEY_LEN]>), CryptoError> {
        let current_iter = self.iteration;
        self.iteration = self
            .iteration
            .checked_add(1)
            .ok_or(CryptoError::Malformed)?;
        let hk = Hkdf::<Sha256>::new(None, &self.chain_key);
        let mut next_chain = [0u8; KEY_LEN];
        let mut msg_key = [0u8; KEY_LEN];

        hk.expand(b"ANONGRAM/SK/chain", &mut next_chain)
            .expect("HKDF");
        hk.expand(b"ANONGRAM/SK/msg", &mut msg_key).expect("HKDF");

        self.chain_key.zeroize();
        self.chain_key = next_chain;
        Ok((current_iter, Zeroizing::new(msg_key)))
    }

    pub fn current_chain_key(&self) -> [u8; KEY_LEN] {
        self.chain_key
    }
}

impl Drop for SenderKeyChain {
    fn drop(&mut self) {
        self.chain_key.zeroize();
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct GroupSenderKeyMessage {
    pub chain_id: u32,
    pub iteration: u32,
    pub ciphertext: Vec<u8>,
    pub signature: [u8; 64],
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct GroupMessagePayload {
    pub mode: GroupMode,
    pub sender_id: [u8; 32],
    pub pairwise_payloads: Option<HashMap<[u8; 32], RatchetMessage>>,
    pub sender_key_message: Option<GroupSenderKeyMessage>,
}

pub struct GroupEncryptionSession {
    pub group_id: [u8; 32],
    pub local_id: [u8; 32],
    pub mode: GroupMode,
    pub participants: HashMap<[u8; 32], [u8; 32]>, // peer_id -> public_key
    pub pairwise_sessions: HashMap<[u8; 32], DoubleRatchet>,
    pub remote_sender_keys: HashMap<[u8; 32], SenderKeyChain>,
    pub our_sender_key: SenderKeyChain,
    distribution_pending: bool,
    pub pending_system_notification: Option<String>,
}

impl GroupEncryptionSession {
    pub fn new(group_id: [u8; 32], local_id: [u8; 32], mode: GroupMode) -> Self {
        Self {
            group_id,
            local_id,
            mode,
            participants: HashMap::new(),
            pairwise_sessions: HashMap::new(),
            remote_sender_keys: HashMap::new(),
            our_sender_key: SenderKeyChain::new(1),
            distribution_pending: false,
            pending_system_notification: None,
        }
    }

    /// Adds a participant into the group session.
    pub fn add_participant(&mut self, peer_id: [u8; 32], public_key: [u8; 32]) {
        if self.participants.insert(peer_id, public_key) == Some(public_key) {
            return;
        }
        self.pairwise_sessions.remove(&peer_id);
        if self.mode == GroupMode::Adaptive && self.participants.len() > MAX_PAIRWISE_PARTICIPANTS {
            self.transition_to_sender_keys();
        } else {
            self.rotate();
        }
    }

    pub fn remove_participant(&mut self, peer_id: &[u8; 32]) {
        if self.participants.remove(peer_id).is_none() {
            return;
        }
        self.pairwise_sessions.remove(peer_id);
        self.rotate();
    }

    fn rotate(&mut self) {
        self.remote_sender_keys.clear();
        let mut id = OsRng.next_u32();
        while id == self.our_sender_key.chain_id {
            id = OsRng.next_u32();
        }
        self.our_sender_key = SenderKeyChain::new(id);
        self.distribution_pending = true;
    }

    /// The caller must deliver each receiving chain over an authenticated pairwise channel.
    /// A failed delivery keeps sending blocked until the whole roster is covered.
    pub fn distribute<F>(&mut self, mut deliver: F) -> Result<(), CryptoError>
    where
        F: FnMut(&[u8; 32], SenderKeyChain) -> Result<(), CryptoError>,
    {
        if self.participants.is_empty() {
            return Err(CryptoError::Encrypt);
        }
        for peer in self.participants.keys() {
            deliver(peer, self.our_sender_key.receiving_chain())?;
        }
        self.distribution_pending = false;
        Ok(())
    }

    pub fn transition_to_sender_keys(&mut self) {
        self.mode = GroupMode::SenderKeys;
        self.pairwise_sessions.clear();
        self.rotate();
        // 3. Set alert
        self.pending_system_notification = Some(
            "В группе более 20 участников. Режим шифрования автоматически переключен на высокоскоростной Sender Keys. Старые ключи уничтожены."
                .to_string(),
        );
    }

    /// Encrypts an outgoing group message.
    pub fn seal_message(&mut self, plaintext: &[u8]) -> Result<GroupMessagePayload, CryptoError> {
        let is_sender_keys = match self.mode {
            GroupMode::StrictPairwise => false,
            GroupMode::SenderKeys => true,
            GroupMode::Adaptive => self.participants.len() > MAX_PAIRWISE_PARTICIPANTS,
        };

        if is_sender_keys {
            if self.distribution_pending || self.participants.is_empty() {
                return Err(CryptoError::Encrypt);
            }
            let mut pending = self.our_sender_key.clone();
            let (iter, msg_key) = pending.ratchet_step()?;
            let mut aad = sender_header(&self.group_id, &self.local_id, pending.chain_id, iter);
            let ct = aead::seal(&msg_key, &aad, plaintext)?;
            aad.extend(&ct);
            let seed = pending
                .signing_seed
                .as_ref()
                .ok_or(CryptoError::Signature)?;
            let signature = sign_ed25519_raw(seed, &aad);
            self.our_sender_key = pending;
            Ok(GroupMessagePayload {
                mode: GroupMode::SenderKeys,
                sender_id: self.local_id,
                pairwise_payloads: None,
                sender_key_message: Some(GroupSenderKeyMessage {
                    chain_id: self.our_sender_key.chain_id,
                    iteration: iter,
                    ciphertext: ct,
                    signature,
                }),
            })
        } else {
            // Pairwise mode: separate message per participant
            if self.pairwise_sessions.is_empty()
                || self
                    .participants
                    .keys()
                    .any(|id| !self.pairwise_sessions.contains_key(id))
            {
                return Err(CryptoError::Encrypt);
            }
            let mut payloads = HashMap::new();
            for (peer_id, session) in self.pairwise_sessions.iter_mut() {
                let msg = session.ratchet_encrypt(plaintext, &self.group_id)?;
                payloads.insert(*peer_id, msg);
            }

            Ok(GroupMessagePayload {
                mode: GroupMode::StrictPairwise,
                sender_id: self.local_id,
                pairwise_payloads: Some(payloads),
                sender_key_message: None,
            })
        }
    }

    /// Decrypts an incoming group message.
    pub fn open_message(&mut self, payload: &GroupMessagePayload) -> Result<Vec<u8>, CryptoError> {
        if let Some(sk_msg) = &payload.sender_key_message {
            let chain = self
                .remote_sender_keys
                .get_mut(&payload.sender_id)
                .ok_or(CryptoError::Decrypt)?;

            if sk_msg.chain_id != chain.chain_id
                || sk_msg.iteration != chain.iteration
                || !self.participants.contains_key(&payload.sender_id)
            {
                return Err(CryptoError::Decrypt);
            }
            let mut aad = sender_header(
                &self.group_id,
                &payload.sender_id,
                sk_msg.chain_id,
                sk_msg.iteration,
            );
            let header_len = aad.len();
            aad.extend(&sk_msg.ciphertext);
            verify_ed25519_raw(&chain.verifying_key, &aad, &sk_msg.signature)?;
            let mut pending = chain.receiving_chain();
            let (_, msg_key) = pending.ratchet_step()?;
            let pt = aead::open(&msg_key, &aad[..header_len], &sk_msg.ciphertext)?;
            *chain = pending;
            Ok(pt)
        } else if let Some(pairwise_map) = &payload.pairwise_payloads {
            let my_msg = pairwise_map
                .get(&self.local_id)
                .ok_or(CryptoError::Decrypt)?;
            let session = self
                .pairwise_sessions
                .get_mut(&payload.sender_id)
                .ok_or(CryptoError::Decrypt)?;

            session.ratchet_decrypt(my_msg, &self.group_id)
        } else {
            Err(CryptoError::Malformed)
        }
    }
}

fn sender_header(group: &[u8; 32], sender: &[u8; 32], id: u32, iter: u32) -> Vec<u8> {
    let mut buf = b"anongram/group/sender/v2".to_vec();
    buf.extend(group);
    buf.extend(sender);
    buf.extend(id.to_be_bytes());
    buf.extend(iter.to_be_bytes());
    buf
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_sender_keys_group_roundtrip() {
        let group_id = [0x77u8; 32];
        let alice_id = [0x01u8; 32];
        let bob_id = [0x02u8; 32];

        let mut alice_session =
            GroupEncryptionSession::new(group_id, alice_id, GroupMode::SenderKeys);
        let mut bob_session = GroupEncryptionSession::new(group_id, bob_id, GroupMode::SenderKeys);

        alice_session.add_participant(bob_id, [2; 32]);
        bob_session.add_participant(alice_id, [1; 32]);
        assert!(alice_session.seal_message(b"too soon").is_err());
        alice_session
            .distribute(|_, chain| {
                bob_session.remote_sender_keys.insert(alice_id, chain);
                Ok(())
            })
            .unwrap();

        // Alice sends message to group
        let msg = alice_session
            .seal_message(b"Hello Group via Sender Keys!")
            .unwrap();

        let mut forged = msg.clone();
        forged.sender_key_message.as_mut().unwrap().signature[0] ^= 1;
        assert!(bob_session.open_message(&forged).is_err());
        // Bob opens it
        let dec = bob_session.open_message(&msg).unwrap();
        assert_eq!(dec, b"Hello Group via Sender Keys!");
        assert!(bob_session.open_message(&msg).is_err());
        alice_session.add_participant([3; 32], [3; 32]);
        let old = alice_session.our_sender_key.current_chain_key();
        alice_session.remove_participant(&bob_id);
        assert_ne!(old, alice_session.our_sender_key.current_chain_key());
        assert!(alice_session.seal_message(b"stale").is_err());
        alice_session
            .distribute(|id, _| {
                assert_ne!(id, &bob_id);
                Ok(())
            })
            .unwrap();
    }

    #[test]
    fn test_adaptive_threshold_transition_at_21() {
        let group_id = [0x88u8; 32];
        let alice_id = [0x01u8; 32];

        let mut group = GroupEncryptionSession::new(group_id, alice_id, GroupMode::Adaptive);

        // Add 20 members -> remains pairwise
        for i in 1..=20 {
            let mut peer_id = [0u8; 32];
            peer_id[0] = i as u8;
            group.add_participant(peer_id, [0xAA; 32]);
        }
        assert_eq!(group.participants.len(), 20);
        assert!(group.pending_system_notification.is_none());

        // Add 21st member -> triggers transition & alert!
        let mut peer_21 = [0u8; 32];
        peer_21[0] = 21;
        group.add_participant(peer_21, [0xAA; 32]);

        assert_eq!(group.participants.len(), 21);
        assert!(group.pending_system_notification.is_some());
        assert!(group
            .pending_system_notification
            .unwrap()
            .contains("В группе более 20 участников"));
    }
}
