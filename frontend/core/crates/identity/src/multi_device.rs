//! Multi-device 1x-CEK + Nx-Wrap envelope and E2EE QR device transfer (`AGDT`).

use rand::{rngs::OsRng, RngCore};
use zeroize::Zeroizing;

use crate::error::IdentityError;
use crypto::aead;
use crypto::kem::{self, HybridCiphertext, HybridPublicKey, HybridSecretKey, X25519_LEN};

const MD_MAGIC: &[u8; 4] = b"AGMD";
const MD_FORMAT: u8 = 1;
const MAX_MD_DEVICES: usize = 64;
const MAX_MD_BLOB: usize = 32 * 1024 * 1024;

const AGDT_MAGIC: &[u8; 4] = b"AGDT";
const AGDT_FORMAT: u8 = 1;
const AGDT_AAD_PREFIX: &[u8] = b"anongram/device-transfer/v1";
const MAX_AGDT_MLKEM_CT: usize = 8192;
const MAX_AGDT_PAYLOAD: usize = 64 * 1024 * 1024;

/// Per-device AEAD-wrapped Content Encryption Key (CEK).
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct WrappedDeviceKey {
    pub device_id: [u8; 16],
    pub wrapped_cek: Vec<u8>,
}

/// Encrypted payload produced once with a single CEK and wrapped for N authorized devices.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct MultiDevicePayload {
    pub wrapped_keys: Vec<WrappedDeviceKey>,
    pub ciphertext: Vec<u8>,
}

impl MultiDevicePayload {
    /// Encodes as `AGMD || 1 || count(u16) || [device_id(16) || len(u32) || wrapped_cek]* || len(u32) || ciphertext`.
    pub fn to_bytes(&self) -> Vec<u8> {
        let mut out = Vec::new();
        out.extend_from_slice(MD_MAGIC);
        out.push(MD_FORMAT);
        out.extend_from_slice(&(self.wrapped_keys.len() as u16).to_be_bytes());
        for wk in &self.wrapped_keys {
            out.extend_from_slice(&wk.device_id);
            out.extend_from_slice(&(wk.wrapped_cek.len() as u32).to_be_bytes());
            out.extend_from_slice(&wk.wrapped_cek);
        }
        out.extend_from_slice(&(self.ciphertext.len() as u32).to_be_bytes());
        out.extend_from_slice(&self.ciphertext);
        out
    }

    pub fn from_bytes(data: &[u8]) -> Result<Self, IdentityError> {
        if data.len() > MAX_MD_BLOB {
            return Err(IdentityError::Malformed);
        }
        let mut r = Reader::new(data);
        if r.take(4)? != MD_MAGIC || r.u8()? != MD_FORMAT {
            return Err(IdentityError::Malformed);
        }
        let count = u16::from_be_bytes(r.array::<2>()?) as usize;
        if count == 0 || count > MAX_MD_DEVICES {
            return Err(IdentityError::Malformed);
        }
        let mut wrapped_keys = Vec::with_capacity(count);
        for _ in 0..count {
            let device_id = r.array::<16>()?;
            let wrapped_cek = r.bytes(256)?;
            wrapped_keys.push(WrappedDeviceKey {
                device_id,
                wrapped_cek,
            });
        }
        let ciphertext = r.bytes(MAX_MD_BLOB)?;
        r.finish()?;
        Ok(Self {
            wrapped_keys,
            ciphertext,
        })
    }
}

/// 1x-CEK + Nx-Wrap multi-device encryption helper.
pub struct MultiDeviceEnvelope;

impl MultiDeviceEnvelope {
    /// Generates 1 random 32-byte CEK, seals `plaintext` once, and wraps the CEK
    /// separately for each `(device_id, device_shared_key)`.
    pub fn encrypt_once_wrap_many(
        plaintext: &[u8],
        aad: &[u8],
        device_keys: &[([u8; 16], [u8; 32])],
    ) -> Result<MultiDevicePayload, IdentityError> {
        if device_keys.is_empty() || device_keys.len() > MAX_MD_DEVICES {
            return Err(IdentityError::Malformed);
        }
        let mut cek = Zeroizing::new([0u8; aead::KEY_LEN]);
        OsRng.fill_bytes(cek.as_mut());

        let ciphertext = aead::seal(&cek, aad, plaintext)?;
        let mut wrapped_keys = Vec::with_capacity(device_keys.len());
        for (device_id, device_shared_key) in device_keys {
            let wrapped_cek = aead::seal(device_shared_key, device_id, cek.as_ref())?;
            wrapped_keys.push(WrappedDeviceKey {
                device_id: *device_id,
                wrapped_cek,
            });
        }

        Ok(MultiDevicePayload {
            wrapped_keys,
            ciphertext,
        })
    }

    /// Convenience helper that filters out revoked devices (`(_, _, true)`) before wrapping.
    pub fn encrypt_for_active_devices(
        plaintext: &[u8],
        aad: &[u8],
        devices: &[([u8; 16], [u8; 32], bool)],
    ) -> Result<MultiDevicePayload, IdentityError> {
        let active: Vec<([u8; 16], [u8; 32])> = devices
            .iter()
            .filter(|(_, _, revoked)| !*revoked)
            .map(|(id, key, _)| (*id, *key))
            .collect();
        Self::encrypt_once_wrap_many(plaintext, aad, &active)
    }

    /// Unwraps the CEK for `device_id` using `device_shared_key` and decrypts `payload`.
    pub fn decrypt_for_device(
        device_id: &[u8; 16],
        device_shared_key: &[u8; 32],
        aad: &[u8],
        payload: &MultiDevicePayload,
    ) -> Result<Vec<u8>, IdentityError> {
        let entry = payload
            .wrapped_keys
            .iter()
            .find(|w| &w.device_id == device_id)
            .ok_or(IdentityError::Decrypt)?;

        let cek_vec = Zeroizing::new(
            aead::open(device_shared_key, device_id, &entry.wrapped_cek)
                .map_err(|_| IdentityError::Decrypt)?,
        );
        if cek_vec.len() != aead::KEY_LEN {
            return Err(IdentityError::Malformed);
        }
        let mut cek = Zeroizing::new([0u8; aead::KEY_LEN]);
        cek.copy_from_slice(&cek_vec);

        aead::open(&cek, aad, &payload.ciphertext).map_err(|_| IdentityError::Decrypt)
    }
}

/// Hybrid PQ (X25519 + ML-KEM-1024 + XChaCha20-Poly1305) encryption for QR device linking.
///
/// Binary layout (`AGDT`):
/// `b"AGDT"(4) || format(u8=1) || x25519_eph(32) || mlkem_ct_len(u32 BE) || mlkem_ct || sealed_len(u32 BE) || sealed_payload`
pub struct DeviceTransferCrypto;

impl DeviceTransferCrypto {
    /// Generates an ephemeral hybrid KEM keypair for the receiving (new) device.
    pub fn generate_keypair() -> HybridSecretKey {
        kem::generate_keypair()
    }

    /// Seals `plain_archive` for `recipient_pk` into an `AGDT` container.
    pub fn seal(
        recipient_pk: &HybridPublicKey,
        plain_archive: &[u8],
    ) -> Result<Vec<u8>, IdentityError> {
        let (ct, ss) = kem::encapsulate(recipient_pk)?;
        let aad = transfer_aad(&ct.x25519_ephemeral, recipient_pk);
        let sealed_payload = aead::seal(&ss, &aad, plain_archive)?;

        let mut out =
            Vec::with_capacity(4 + 1 + X25519_LEN + 4 + ct.mlkem.len() + 4 + sealed_payload.len());
        out.extend_from_slice(AGDT_MAGIC);
        out.push(AGDT_FORMAT);
        out.extend_from_slice(&ct.x25519_ephemeral);
        out.extend_from_slice(&(ct.mlkem.len() as u32).to_be_bytes());
        out.extend_from_slice(&ct.mlkem);
        out.extend_from_slice(&(sealed_payload.len() as u32).to_be_bytes());
        out.extend_from_slice(&sealed_payload);
        Ok(out)
    }

    /// Opens an `AGDT` transfer archive using the recipient's `HybridSecretKey`.
    pub fn open(
        recipient_sk: &HybridSecretKey,
        blob: &[u8],
    ) -> Result<Zeroizing<Vec<u8>>, IdentityError> {
        if blob.len() > MAX_AGDT_PAYLOAD {
            return Err(IdentityError::Malformed);
        }
        let mut r = Reader::new(blob);
        if r.take(4)? != AGDT_MAGIC || r.u8()? != AGDT_FORMAT {
            return Err(IdentityError::Malformed);
        }
        let x25519_ephemeral = r.array::<X25519_LEN>()?;
        let mlkem = r.bytes(MAX_AGDT_MLKEM_CT)?;
        let sealed_payload = r.bytes(MAX_AGDT_PAYLOAD)?;
        r.finish()?;

        let ct = HybridCiphertext {
            x25519_ephemeral,
            mlkem,
        };
        let ss = recipient_sk.decapsulate(&ct)?;
        let aad = transfer_aad(&ct.x25519_ephemeral, recipient_sk.public_key());
        let plain = aead::open(&ss, &aad, &sealed_payload).map_err(|_| IdentityError::Decrypt)?;
        Ok(Zeroizing::new(plain))
    }
}

fn transfer_aad(x25519_eph: &[u8; X25519_LEN], recipient_pk: &HybridPublicKey) -> Vec<u8> {
    let mut aad = Vec::with_capacity(AGDT_AAD_PREFIX.len() + X25519_LEN * 2);
    aad.extend_from_slice(AGDT_AAD_PREFIX);
    aad.extend_from_slice(x25519_eph);
    aad.extend_from_slice(&recipient_pk.x25519);
    aad
}

struct Reader<'a> {
    data: &'a [u8],
    pos: usize,
}

impl<'a> Reader<'a> {
    fn new(data: &'a [u8]) -> Self {
        Self { data, pos: 0 }
    }

    fn take(&mut self, n: usize) -> Result<&'a [u8], IdentityError> {
        let end = self.pos.checked_add(n).ok_or(IdentityError::Malformed)?;
        if end > self.data.len() {
            return Err(IdentityError::Malformed);
        }
        let slice = &self.data[self.pos..end];
        self.pos = end;
        Ok(slice)
    }

    fn u8(&mut self) -> Result<u8, IdentityError> {
        Ok(self.take(1)?[0])
    }

    fn array<const N: usize>(&mut self) -> Result<[u8; N], IdentityError> {
        self.take(N)?
            .try_into()
            .map_err(|_| IdentityError::Malformed)
    }

    fn bytes(&mut self, max: usize) -> Result<Vec<u8>, IdentityError> {
        let len = u32::from_be_bytes(self.array::<4>()?) as usize;
        if len > max {
            return Err(IdentityError::Malformed);
        }
        Ok(self.take(len)?.to_vec())
    }

    fn finish(&self) -> Result<(), IdentityError> {
        if self.pos == self.data.len() {
            Ok(())
        } else {
            Err(IdentityError::Malformed)
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn multi_device_1x_encrypt_5_devices_and_revoked_excluded() {
        let devices = vec![
            ([1u8; 16], [0x11u8; 32], false),
            ([2u8; 16], [0x22u8; 32], false),
            ([3u8; 16], [0x33u8; 32], false),
            ([4u8; 16], [0x44u8; 32], false),
            ([5u8; 16], [0x55u8; 32], false),
            ([9u8; 16], [0x99u8; 32], true), // revoked!
        ];
        let plaintext = b"Secret multi-device message payload";
        let aad = b"chat:room-42:msg-1";

        let payload =
            MultiDeviceEnvelope::encrypt_for_active_devices(plaintext, aad, &devices).unwrap();
        assert_eq!(payload.wrapped_keys.len(), 5);

        let serialized = payload.to_bytes();
        let parsed = MultiDevicePayload::from_bytes(&serialized).unwrap();
        assert_eq!(parsed, payload);

        for (id, key, revoked) in &devices {
            if *revoked {
                assert_eq!(
                    MultiDeviceEnvelope::decrypt_for_device(id, key, aad, &parsed).err(),
                    Some(IdentityError::Decrypt)
                );
            } else {
                let decrypted =
                    MultiDeviceEnvelope::decrypt_for_device(id, key, aad, &parsed).unwrap();
                assert_eq!(decrypted, plaintext);
            }
        }

        // Wrong shared key or wrong AAD fails
        assert_eq!(
            MultiDeviceEnvelope::decrypt_for_device(&[1u8; 16], &[0xFEu8; 32], aad, &parsed).err(),
            Some(IdentityError::Decrypt)
        );
        assert_eq!(
            MultiDeviceEnvelope::decrypt_for_device(&[1u8; 16], &[0x11u8; 32], b"wrong", &parsed)
                .err(),
            Some(IdentityError::Decrypt)
        );
    }

    #[test]
    fn device_transfer_crypto_roundtrip_with_serialized_keys() {
        let sk = DeviceTransferCrypto::generate_keypair();
        let pk_bytes = sk.public_key().to_bytes();
        let sk_bytes = sk.to_bytes();

        let pk_parsed = HybridPublicKey::from_bytes(&pk_bytes).unwrap();
        let sk_parsed = HybridSecretKey::from_bytes(&sk_bytes).unwrap();

        let archive = b"{\"mnemonic\":\"...\",\"chats\":[1,2,3]}";
        let agdt = DeviceTransferCrypto::seal(&pk_parsed, archive).unwrap();
        assert_eq!(&agdt[0..4], b"AGDT");
        assert_eq!(agdt[4], 1);

        let opened = DeviceTransferCrypto::open(&sk_parsed, &agdt).unwrap();
        assert_eq!(&*opened, archive);

        // Wrong recipient key fails
        let eve_sk = DeviceTransferCrypto::generate_keypair();
        assert_eq!(
            DeviceTransferCrypto::open(&eve_sk, &agdt).err(),
            Some(IdentityError::Decrypt)
        );

        // Tampered AGDT fails
        let mut tampered = agdt.clone();
        let last = tampered.len() - 1;
        tampered[last] ^= 1;
        assert!(DeviceTransferCrypto::open(&sk_parsed, &tampered).is_err());

        // Bad magic rejected
        let mut bad_magic = agdt;
        bad_magic[0] = b'X';
        assert_eq!(
            DeviceTransferCrypto::open(&sk_parsed, &bad_magic).err(),
            Some(IdentityError::Malformed)
        );
    }
}
