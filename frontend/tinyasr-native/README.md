# Downloadable TinyASR Android engine

The APK does not contain the native engine or any model. This directory builds a
standalone Android JNI shared object (ARM64, API 28, 16 KiB page alignment) in
GitHub Actions via `.github/workflows/build-tinyasr-native.yml`. Do not build
locally: see the repository AGENTS.md.

`vendor/tinyasr` contains the Apache-2.0 source snapshot from
[dkaraush/tinyasr](https://github.com/dkaraush/tinyasr), revision
`c2e03f26442ab2e4b9e14c3919a85eede2f86d84`. Only the buildable source, public
headers, original README and license are included. This snapshot has no
external Rust dependencies and requires no source downloads in CI. The
upstream README and license remain unchanged.

A successful workflow emits `libanongram_tinyasr.so`, the source license and
revision, the exported symbol list, and `SHA256SUMS`. Publish them to the
versioned AnonGram assets release, and update the app's version-pinned SHA-256
and exact byte-length entries before distributing an APK that references that
release. Do not overwrite binaries under URLs/hash versions already shipped.

The app calls `TinyAsrNative.ensureLoaded(path)` with the verified local path.
The engine validates the API version. It runs entirely on the device; language
identification, VAD, punctuation/paragraph formatting and recognition use
local files, with no network calls.
