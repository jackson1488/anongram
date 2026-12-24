# AnonGram relay and Android message encryption

## Trust boundaries

The Rust relay stores and routes encrypted envelopes. It sees sender and recipient identifiers, timestamps, device identities, profiles, group names, membership, roles, invitations and push tokens. These records reveal relationships. Anonymous forwarding omits the original sender from the forwarded message.

A public ID is the lowercase SHA-256 hex digest of the canonical master verification key. Its input is the 32-byte Ed25519 key, the ML-DSA key length as a big-endian u32 and the ML-DSA-87 key. Clients must already know which public ID they intend to contact. Compare fingerprints out of band when establishing a new contact. The server can still misrepresent search results or withhold messages.

## Signed prekeys

The master requests a challenge for `update_prekeys` and posts this structure to `/api/v1/prekeys`. Times are Unix seconds. Both signatures use the hybrid signature module's `anongram/sig/v1` framing.

```json
{
  "publicId": "<64 hex characters>",
  "nonce": "<challenge>",
  "x25519Hex": "<32 bytes in hex>",
  "mlkemBase64": "<1568 bytes in standard padded base64>",
  "expiresAt": 1800000000,
  "signature": { "ed25519Hex": "...", "mldsaBase64": "..." },
  "prekeySignature": { "ed25519Hex": "...", "mldsaBase64": "..." }
}
```

The two signed UTF-8 strings have no trailing newline.

```text
ANONGRAM_AUTH_V1|update_prekeys|{publicId}|{nonce}|{x25519Hex}:{mlkemBase64}:{expiresAt}
ANONGRAM_PREKEY_V1|{publicId}|{x25519Hex}|{mlkemBase64}|{expiresAt}
```

The relay consumes the challenge and verifies both proofs. The lookup at `GET /api/v1/prekeys/{publicId}` returns the second proof in `signature` together with the key fields, expiry, public ID, `masterEd25519Hex` and `masterMldsaBase64`. The receiver recomputes the ID and checks both signatures on the prekey transcript. An absent, expired or invalid record blocks peer encryption. The legacy AGPB slot is unused.

Android checks for rotation on startup, reconnect and periodic foreground sync. Keys expire after six days. Receivers accept at most seven days of remaining validity and cache verified keys for at most five minutes. The previous encrypted secret remains available for delayed delivery for two days after rotation. Expired secrets are pruned on access. A device offline for longer can miss messages. A still-valid signed prekey can be replayed until expiry.

## Envelopes

Android directs one AES-GCM payload key to the recipient's hybrid X25519 and ML-KEM-1024 key. The corresponding account wrap is repeated for each target device ID. Only devices holding the matching private key can open that wrap. Sender-side device sync uses separate device keys checked against the signed passport. The Rust X25519 Double Ratchet is an independent module. Android direct messages do not provide per-message forward secrecy.

Android group ciphertexts carry a hybrid master signature over the following UTF-8 string.

```text
ANONGRAM_GROUP_V1|{groupId}|{senderId}|{epoch}|{shieldLevel}|{ciphertextB64}
```

The outer `ciphertextB64` is base64 of a JSON object with `ed`, `ml`, `sigEd`, `sigMl`, `epoch` and `ct`. The signed epoch travels with the ciphertext for offline delivery. Membership changes advance the server epoch. The first sender-key distribution in each epoch uses verified recipient prekeys. Sender-key messages require the current epoch and a valid signature before advancing the receiving chain. Linked devices without a master seed cannot sign group sends. Distribution currently relies on relay delivery without individual acknowledgements.

## Rollout from v635

1. Back up the relay database and deploy `backend-rust` before enabling the new Android build. The relay adds an expiry column and membership triggers. Old challenge-only records are ineligible for lookup. The TypeScript demo is disabled by default.
2. Update conversation participants together. Each master device must connect to publish a signed prekey. Unsigned historical group envelopes and obsolete epochs are rejected. Verify direct, group, offline and linked-device delivery with test accounts before wider deployment.
3. After a successful legacy PIN unlock, Android upgrades the verifier to Argon2id with a Keystore HMAC. Existing SQLCipher files retain their previous derivation until the user sets a new passcode and rekey succeeds. New passcodes use Argon2id with 64 MiB, three passes and one lane, with separate verifier and database domains.
4. Rotate any previously deployed static TURN credentials. Configure coturn REST with the same secret as `ANONGRAM_TURN_SECRET` (at least 32 bytes) and a TLS URI in `ANONGRAM_TURNS_URL`. An authenticated `GET /api/v1/turn` uses signed read action `turn_credentials` and target `turn`. Credentials expire in ten minutes. Calling code must supply a fresh relay configuration.
5. Provision Rust command handling with the trusted master key and a private persistent per-account directory through `KernelCommander::configure_push`. Keep the directory across restarts. A stateless receiver cannot execute remote commands.
6. The default Android API domain accepts ISRG Root X2 and X1 certificate chains. Ship new pins before changing certificate authorities. Reinstall legacy voice packs to obtain verified artifacts. The translation archive remains unavailable until a digest is published.
