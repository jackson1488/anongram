//! Master Password KDF (Key Derivation Function).
//!
//! Synthesizes secure 256-bit database encryption and session unlock keys from master passphrase.

use argon2::{Algorithm, Argon2, Params, Version};
use crypto::aead::KEY_LEN;
use sha2::{Digest, Sha256};
use subtle::ConstantTimeEq;
use zeroize::Zeroize;

use crate::error::SecurityError;

pub struct PasswordKdf;

impl PasswordKdf {
    /// Derives 256-bit database encryption key from password and salt.
    pub fn derive_key(password: &str, salt: &[u8; 16]) -> Result<[u8; KEY_LEN], SecurityError> {
        Self::derive_bytes(password.as_bytes(), salt, b"anongram/password/v2")
    }

    pub fn derive_bytes(
        password: &[u8],
        salt: &[u8],
        purpose: &[u8],
    ) -> Result<[u8; KEY_LEN], SecurityError> {
        if password.is_empty() || salt.len() < 16 {
            return Err(SecurityError::AuthFailed);
        }
        let domain_salt = Sha256::new()
            .chain_update(purpose)
            .chain_update(salt)
            .finalize();
        let params =
            Params::new(65536, 3, 1, Some(KEY_LEN)).map_err(|_| SecurityError::KdfFailed)?;
        let mut okm = [0u8; KEY_LEN];
        Argon2::new(Algorithm::Argon2id, Version::V0x13, params)
            .hash_password_into(password, &domain_salt, &mut okm)
            .map_err(|_| SecurityError::KdfFailed)?;
        Ok(okm)
    }

    /// Verifies password against stored verification hash.
    pub fn verify_password(password: &str, salt: &[u8; 16], expected: &[u8; KEY_LEN]) -> bool {
        match Self::derive_key(password, salt) {
            Ok(mut derived) => {
                let matches = bool::from(derived.ct_eq(expected));
                derived.zeroize();
                matches
            }
            Err(_) => false,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_password_derivation_deterministic() {
        let salt = [0x42u8; 16];
        let k1 = PasswordKdf::derive_key("SuperSecretPassword123!", &salt).unwrap();
        let k2 = PasswordKdf::derive_key("SuperSecretPassword123!", &salt).unwrap();
        assert_eq!(k1, k2);

        let k3 = PasswordKdf::derive_key("WrongPassword", &salt).unwrap();
        assert_ne!(k1, k3);
    }
}
