# AnonGram

- `frontend/` — Rust core and Android client (Kotlin and Jetpack Compose).
- `backend-rust/` — production relay and public key directory.
- `backend/` — unauthenticated TypeScript prototype, disabled by default. Use only with throwaway data on localhost.

Frontend and backend are developed independently. All builds run in GitHub Actions.

See [protocol and rollout from v635](PROTOCOL.md) before updating the relay or mobile clients.
