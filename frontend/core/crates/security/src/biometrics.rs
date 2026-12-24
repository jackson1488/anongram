//! Biometrics and Hardware Enclave Bridge.

use crypto::aead::KEY_LEN;
use zeroize::Zeroize;

use crate::error::SecurityError;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum BiometricType {
    Fingerprint,
    FaceId,
    HardwarePin,
}

pub struct BiometricAuth;

impl BiometricAuth {
    /// A byte string is not evidence of biometric authentication. Key release
    /// must happen in the platform's authenticated keystore implementation.
    pub fn release_enclave_key(
        _bio_type: BiometricType,
        _challenge_token: &[u8; 32],
    ) -> Result<[u8; KEY_LEN], SecurityError> {
        Err(SecurityError::AuthFailed)
    }

    /// Safely clears secret memory buffer.
    pub fn purge_key(key: &mut [u8; KEY_LEN]) {
        key.zeroize();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_biometric_release_and_purge() {
        let challenge = [0x77u8; 32];
        assert!(
            BiometricAuth::release_enclave_key(BiometricType::Fingerprint, &challenge).is_err()
        );
        let mut key = [1; KEY_LEN];
        BiometricAuth::purge_key(&mut key);
        assert_eq!(key, [0u8; KEY_LEN]);
    }
}
