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

## Device sessions after v645

Each installation generates its own X25519 and ML-KEM-1024 prekey. For the master, the public key and proof use the account endpoint above. A linked installation posts a device signature and a fresh challenge signature to `/api/v1/linked-prekeys`. Lookup uses `/api/v1/linked-prekeys/{publicId}/{deviceId}`. The signed UTF-8 transcript is

```text
ANONGRAM_LINKED_KEM_V1|{publicId}|{deviceId}|{expiresAt}|{base64(x25519 || mlkem)}
```

The challenge action is `update_prekeys` with this transcript as its extra field. The relay checks the device registration, expiry and revocation. The receiving client independently checks the proof against the Ed25519 device key in the signed account passport. Linked devices rely on Ed25519 for this signature. Android rejects older passport versions than the highest version it has persisted.

### Personal messages and copies to the sender's devices

Android encrypts each payload once with a random AES-256-GCM key and 12-byte IV. Each target device receives an independent Double Ratchet wrap of that key. The sender and target account and device IDs and the SHA-256 digest of the encrypted payload are authenticated. The SQLite session selector includes both device identities, the remote verification key and a handshake ID. The same device pair uses one duplex chain pair. Concurrent initiations can coexist, with the lexicographically smallest session ID selected for sending.

The compact binary wrap uses big-endian integers. The whole packet is base64-encoded in `wrappedCekB64`.

```text
DR1 | handshake_id[32] | init_flag[1] | optional_kem_ciphertext[1600]
    | ratchet_public[32] | previous_chain_length[u32] | counter[u32]
    | sealed_payload_key | Ed25519_signature[64]
```

The initial secret comes from hybrid encapsulation to the verified device prekey. The handshake ID is SHA-256 of that encapsulation. The initiator repeats the public encapsulation until it processes a reply. The responding device uses its prekey's X25519 secret for the first receive step and generates a fresh DH key for its reply. The Rust module advances the symmetric chain on each message and rotates the DH keys on direction changes. It retains at most 256 skipped keys. A missing prekey on first contact blocks delivery. Sessions require access to the unlocked SQLCipher database. The background worker defers locked or inactive accounts.

The Android database commits all outbound ratchet updates for one fan-out together. Transport enqueueing happens separately, so a crash can still skip counters. Inbound state and a pending plaintext record are committed in one SQLCipher transaction after authentication. The record is removed after the handler returns. Duplicate handling in the chat database uses message IDs. Local chat history is still readable after an authorized unlock. An initial one-way chain depends on the recipient's retained prekey until a fresh DH response. This custom protocol has no continuous post-quantum ratcheting or independent interoperability audit.

### History and groups

A linked device requests missed records on connection, starting at its link time or the last synchronization checkpoint with an overlap. The device settings screen can request older history explicitly. The master must have the database unlocked. It reads pages ordered by timestamp and message ID, filters deleted and ineligible chats, and sends at most 32 records per page. This catch-up passes message data and attachment references. Initial QR transfer handles media files separately. A completion notice is a send-side checkpoint, not a receipt for every page.

Android group ciphertexts carry a hybrid master signature over the following UTF-8 string.

```text
ANONGRAM_GROUP_V1|{groupId}|{senderId}|{epoch}|{shieldLevel}|{ciphertextB64}
```

The outer `ciphertextB64` is base64 of a JSON object with `ed`, `ml`, `sigEd`, `sigMl`, `epoch` and `ct`. The signed epoch travels with the ciphertext for offline delivery. Membership changes advance the server epoch. The first sender-key distribution in each epoch uses verified recipient prekeys. Sender-key messages require the current epoch and a valid signature before advancing the receiving chain. Linked devices without a master seed cannot sign group sends. After accepting a signed distribution, each receiving master sends a signed pairwise acknowledgement of its ciphertext digest. Until then, the sending master retains the encrypted distribution in the groups database and retries the outstanding wraps on the next send in that epoch. Linked devices receive group message copies through their own device sessions with the master.

## Rollout from v635 or v645

1. Back up the relay database and deploy `backend-rust` before enabling the new Android build. The relay adds an expiry column, membership triggers and a linked prekey directory. Old challenge-only records are ineligible for lookup. The TypeScript demo is disabled by default.
2. Update conversation participants together. Every active installation must connect to publish its own signed prekey. Old personal and sibling wraps cannot be opened by this version. Already stored chat messages retain their database format. Unsigned historical group envelopes and obsolete epochs are rejected. Verify direct, group, offline and linked-device delivery with test accounts before wider deployment.
3. After a successful legacy PIN unlock, Android upgrades the verifier to Argon2id with a Keystore HMAC. After PIN verification the app migrates the groups database first and the main database second. A pending migration flag allows a retry after interruption. PBKDF2 remains available for the first unlock of older installations. Biometric unlock alone does not migrate PIN derivation. Downgrading the APK can prevent access to migrated databases. New passcodes use Argon2id with 64 MiB, three passes and one lane, with separate verifier and database domains.
4. Rotate any previously deployed static TURN credentials. Configure coturn REST with the same secret as `ANONGRAM_TURN_SECRET` (at least 32 bytes) and a TLS URI in `ANONGRAM_TURNS_URL`. An authenticated `GET /api/v1/turn` uses signed read action `turn_credentials` and target `turn`. Credentials expire in ten minutes. Calling code must supply a fresh relay configuration.
5. Provision Rust command handling with the trusted master key and a private persistent per-account directory through `KernelCommander::configure_push`. Keep the directory across restarts. A stateless receiver cannot execute remote commands.
6. The default Android API domain accepts ISRG Root X2 and X1 certificate chains. Ship new pins before changing certificate authorities. Reinstall legacy voice packs to obtain verified artifacts. The translation archive remains unavailable until a digest is published.
