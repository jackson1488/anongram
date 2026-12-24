//! X25519 Double Ratchet. The initial shared secret may come from a hybrid KEM.
//! Header fields are authenticated. Never commit speculative receive state.
use std::collections::VecDeque;
use zeroize::Zeroizing;

const MAX_SKIP: u32 = 256;
type Skipped = ([u8; 32], u32, Zeroizing<[u8; 32]>);

use hkdf::Hkdf;
use rand::rngs::OsRng;
use sha2::Sha256;
use x25519_dalek::{PublicKey as XPublic, StaticSecret};
use zeroize::Zeroize;

use crate::aead::{self, KEY_LEN};
use crate::error::CryptoError;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RatchetMessage {
    pub sender_dh_public: [u8; 32],
    pub previous_chain_length: u32,
    pub sequence_counter: u32,
    pub ciphertext: Vec<u8>,
}

pub struct DoubleRatchet {
    previous_chain_length: u32,
    skipped: VecDeque<Skipped>,
    root_key: [u8; KEY_LEN],
    local_dh_secret: StaticSecret,
    pub local_dh_public: [u8; 32],
    remote_dh_public: Option<[u8; 32]>,
    sending_chain_key: [u8; KEY_LEN],
    receiving_chain_key: Option<[u8; KEY_LEN]>,
    send_counter: u32,
    recv_counter: u32,
}

impl DoubleRatchet {
    /// Initializes Alice's side of the Double Ratchet (initiator).
    pub fn new_initiator(
        shared_master_key: [u8; KEY_LEN],
        remote_dh_public: [u8; 32],
    ) -> Result<Self, CryptoError> {
        let local_secret = StaticSecret::random_from_rng(OsRng);
        let local_public = XPublic::from(&local_secret).to_bytes();

        let remote_xpublic = XPublic::from(remote_dh_public);
        let dh_shared = local_secret.diffie_hellman(&remote_xpublic);

        if !dh_shared.was_contributory() {
            return Err(CryptoError::Kem);
        }
        // KDF root step
        let (root_key, sending_chain_key) = kdf_root_step(&shared_master_key, dh_shared.as_bytes());

        Ok(Self {
            root_key,
            local_dh_secret: local_secret,
            local_dh_public: local_public,
            remote_dh_public: Some(remote_dh_public),
            sending_chain_key,
            receiving_chain_key: None,
            send_counter: 0,
            recv_counter: 0,
            previous_chain_length: 0,
            skipped: VecDeque::new(),
        })
    }

    /// Initializes Bob's side of the Double Ratchet (responder).
    pub fn new_responder(shared_master_key: [u8; KEY_LEN], local_dh_secret: StaticSecret) -> Self {
        let local_public = XPublic::from(&local_dh_secret).to_bytes();

        Self {
            root_key: shared_master_key,
            local_dh_secret,
            local_dh_public: local_public,
            remote_dh_public: None,
            sending_chain_key: [0u8; KEY_LEN],
            receiving_chain_key: None,
            send_counter: 0,
            recv_counter: 0,
            previous_chain_length: 0,
            skipped: VecDeque::new(),
        }
    }

    /// Encrypts a message using a fresh single-use message key derived from the symmetric KDF chain.
    /// The message key is discarded (zeroized) immediately after encryption.
    pub fn ratchet_encrypt(
        &mut self,
        plaintext: &[u8],
        aad: &[u8],
    ) -> Result<RatchetMessage, CryptoError> {
        if self.remote_dh_public.is_none() {
            return Err(CryptoError::Encrypt);
        }
        let counter = self.send_counter;
        let next = counter.checked_add(1).ok_or(CryptoError::Encrypt)?;
        let (next_chain, key) = kdf_chain_step(&self.sending_chain_key);
        let key = Zeroizing::new(key);
        let mut msg = RatchetMessage {
            sender_dh_public: self.local_dh_public,
            previous_chain_length: self.previous_chain_length,
            sequence_counter: counter,
            ciphertext: vec![],
        };
        msg.ciphertext = aead::seal(&key, &msg.aad(aad), plaintext)?;
        self.sending_chain_key.zeroize();
        self.sending_chain_key = next_chain;
        self.send_counter = next;
        Ok(msg)
    }

    pub fn ratchet_decrypt(
        &mut self,
        msg: &RatchetMessage,
        aad: &[u8],
    ) -> Result<Vec<u8>, CryptoError> {
        let header = msg.aad(aad);
        if let Some(i) = self
            .skipped
            .iter()
            .position(|(dh, n, _)| *dh == msg.sender_dh_public && *n == msg.sequence_counter)
        {
            let pt = aead::open(&self.skipped[i].2, &header, &msg.ciphertext)?;
            self.skipped.remove(i);
            return Ok(pt);
        }
        let mut pending = Self {
            root_key: self.root_key,
            local_dh_secret: self.local_dh_secret.clone(),
            local_dh_public: self.local_dh_public,
            remote_dh_public: self.remote_dh_public,
            sending_chain_key: self.sending_chain_key,
            receiving_chain_key: self.receiving_chain_key,
            send_counter: self.send_counter,
            recv_counter: self.recv_counter,
            previous_chain_length: self.previous_chain_length,
            skipped: VecDeque::new(),
        };
        if pending.remote_dh_public != Some(msg.sender_dh_public) {
            pending.skip_until(msg.previous_chain_length)?;
            pending.dh_ratchet_step(msg.sender_dh_public)?;
        }
        pending.skip_until(msg.sequence_counter)?;
        let key = pending.take_key()?;
        let pt = aead::open(&key, &header, &msg.ciphertext)?;
        self.skipped.append(&mut pending.skipped);
        while self.skipped.len() > MAX_SKIP as usize {
            self.skipped.pop_front();
        }
        pending.skipped = std::mem::take(&mut self.skipped);
        *self = pending;
        Ok(pt)
    }

    fn take_key(&mut self) -> Result<Zeroizing<[u8; KEY_LEN]>, CryptoError> {
        let chain = self
            .receiving_chain_key
            .as_mut()
            .ok_or(CryptoError::Decrypt)?;
        self.recv_counter = self
            .recv_counter
            .checked_add(1)
            .ok_or(CryptoError::Decrypt)?;
        let (next, key) = kdf_chain_step(chain);
        chain.zeroize();
        *chain = next;
        Ok(Zeroizing::new(key))
    }

    fn skip_until(&mut self, n: u32) -> Result<(), CryptoError> {
        let gap = n
            .checked_sub(self.recv_counter)
            .ok_or(CryptoError::Decrypt)?;
        if gap > MAX_SKIP - self.skipped.len() as u32 {
            return Err(CryptoError::Decrypt);
        }
        while self.recv_counter < n {
            let dh = self.remote_dh_public.ok_or(CryptoError::Decrypt)?;
            let index = self.recv_counter;
            let key = self.take_key()?;
            self.skipped.push_back((dh, index, key));
        }
        Ok(())
    }

    fn dh_ratchet_step(&mut self, new_remote_dh: [u8; 32]) -> Result<(), CryptoError> {
        self.previous_chain_length = self.send_counter;
        self.recv_counter = 0;
        self.remote_dh_public = Some(new_remote_dh);
        let remote_xpublic = XPublic::from(new_remote_dh);

        // 1. Receive DH step
        let dh_recv = self.local_dh_secret.diffie_hellman(&remote_xpublic);
        if !dh_recv.was_contributory() {
            return Err(CryptoError::Kem);
        }
        let (root_after_recv, recv_chain) = kdf_root_step(&self.root_key, dh_recv.as_bytes());
        self.root_key.zeroize();
        self.receiving_chain_key.zeroize();
        self.root_key = root_after_recv;
        self.receiving_chain_key = Some(recv_chain);

        // 2. Fresh local DH generation for sending
        let fresh_local_secret = StaticSecret::random_from_rng(OsRng);
        self.local_dh_public = XPublic::from(&fresh_local_secret).to_bytes();
        let dh_send = fresh_local_secret.diffie_hellman(&remote_xpublic);
        let (root_after_send, send_chain) = kdf_root_step(&self.root_key, dh_send.as_bytes());
        self.root_key.zeroize();
        self.sending_chain_key.zeroize();
        self.root_key = root_after_send;
        self.sending_chain_key = send_chain;
        self.local_dh_secret = fresh_local_secret;
        self.send_counter = 0;
        Ok(())
    }
}

impl RatchetMessage {
    fn aad(&self, aad: &[u8]) -> Vec<u8> {
        let mut header = aad.to_vec();
        header.extend(self.sender_dh_public);
        header.extend(self.previous_chain_length.to_be_bytes());
        header.extend(self.sequence_counter.to_be_bytes());
        header
    }
}

impl Drop for DoubleRatchet {
    fn drop(&mut self) {
        self.root_key.zeroize();
        self.sending_chain_key.zeroize();
        if let Some(chain) = self.receiving_chain_key.as_mut() {
            chain.zeroize();
        }
    }
}

/// Symmetric KDF chain advancement: derives (next_chain_key, message_key).
fn kdf_chain_step(chain_key: &[u8; KEY_LEN]) -> ([u8; KEY_LEN], [u8; KEY_LEN]) {
    let hk = Hkdf::<Sha256>::new(None, chain_key);
    let mut next_chain = [0u8; KEY_LEN];
    let mut message_key = [0u8; KEY_LEN];

    hk.expand(b"ANONGRAM/chain-advance", &mut next_chain)
        .expect("HKDF expand");
    hk.expand(b"ANONGRAM/message-key", &mut message_key)
        .expect("HKDF expand");

    (next_chain, message_key)
}

/// Asymmetric root KDF step: derives (next_root_key, chain_key).
fn kdf_root_step(root_key: &[u8; KEY_LEN], dh_out: &[u8]) -> ([u8; KEY_LEN], [u8; KEY_LEN]) {
    let hk = Hkdf::<Sha256>::new(Some(root_key), dh_out);
    let mut next_root = [0u8; KEY_LEN];
    let mut chain_key = [0u8; KEY_LEN];

    hk.expand(b"ANONGRAM/root-advance", &mut next_root)
        .expect("HKDF expand");
    hk.expand(b"ANONGRAM/chain-init", &mut chain_key)
        .expect("HKDF expand");

    (next_root, chain_key)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_double_ratchet_continuous_steps() {
        let master = [0x77u8; KEY_LEN];

        let bob_init_secret = StaticSecret::random_from_rng(OsRng);
        let bob_init_public = XPublic::from(&bob_init_secret).to_bytes();

        let mut alice = DoubleRatchet::new_initiator(master, bob_init_public).unwrap();
        let mut bob = DoubleRatchet::new_responder(master, bob_init_secret);

        // 1. Alice sends 3 consecutive messages without waiting for Bob
        // Each message must have a unique key derived from KDF chain
        let m1 = alice.ratchet_encrypt(b"Hello Bob 1", b"aad").unwrap();
        let m2 = alice.ratchet_encrypt(b"Hello Bob 2", b"aad").unwrap();
        let m3 = alice.ratchet_encrypt(b"Hello Bob 3", b"aad").unwrap();

        assert_eq!(m1.sequence_counter, 0);
        assert_eq!(m2.sequence_counter, 1);
        assert_eq!(m3.sequence_counter, 2);

        // Bob receives all 3 in order
        let d1 = bob.ratchet_decrypt(&m1, b"aad").unwrap();
        let d2 = bob.ratchet_decrypt(&m2, b"aad").unwrap();
        let d3 = bob.ratchet_decrypt(&m3, b"aad").unwrap();

        assert_eq!(d1, b"Hello Bob 1");
        assert_eq!(d2, b"Hello Bob 2");
        assert_eq!(d3, b"Hello Bob 3");

        // 2. Bob replies to Alice -> triggers DH Ratchet step!
        let bob_reply = bob
            .ratchet_encrypt(b"Hey Alice, got your 3 messages!", b"aad")
            .unwrap();
        let alice_decrypted = alice.ratchet_decrypt(&bob_reply, b"aad").unwrap();
        assert_eq!(alice_decrypted, b"Hey Alice, got your 3 messages!");
    }

    #[test]
    fn reject_forgery_without_consuming_keys_and_handle_reordering_across_turns() {
        let secret = StaticSecret::random_from_rng(OsRng);
        let mut alice =
            DoubleRatchet::new_initiator([1; 32], XPublic::from(&secret).to_bytes()).unwrap();
        let mut bob = DoubleRatchet::new_responder([1; 32], secret);
        assert!(DoubleRatchet::new_initiator([1; 32], [0; 32]).is_err());
        assert!(bob.ratchet_encrypt(b"early", b"").is_err());
        let first = alice.ratchet_encrypt(b"first", b"").unwrap();
        let second = alice.ratchet_encrypt(b"second", b"").unwrap();
        let late = alice.ratchet_encrypt(b"late", b"").unwrap();
        let mut forged = second.clone();
        forged.sequence_counter = u32::MAX;
        assert!(bob.ratchet_decrypt(&forged, b"").is_err());
        assert!(bob.ratchet_decrypt(&second, b"wrong").is_err());
        assert_eq!(bob.ratchet_decrypt(&second, b"").unwrap(), b"second");
        assert!(bob.ratchet_decrypt(&first, b"wrong").is_err());
        assert_eq!(bob.ratchet_decrypt(&first, b"").unwrap(), b"first");
        assert!(bob.ratchet_decrypt(&first, b"").is_err());
        let reply = bob.ratchet_encrypt(b"reply", b"").unwrap();
        alice.ratchet_decrypt(&reply, b"").unwrap();
        let next = alice.ratchet_encrypt(b"next", b"").unwrap();
        bob.ratchet_decrypt(&next, b"").unwrap();
        assert_eq!(bob.ratchet_decrypt(&late, b"").unwrap(), b"late");
        assert!(bob.ratchet_decrypt(&late, b"").is_err());
    }
}
pub mod device;
