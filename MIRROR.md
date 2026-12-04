# Public build mirror

This repository is a build-only mirror of the private UNWRITTEN STUDIO repository, published as a single
snapshot (no Git history) so that CI runs on free GitHub-hosted Ubuntu runners. The original repository is unchanged.

Differences from the original:
- `.github/workflows/build.yml` runs only on pushes to `main` and manual runs (no pull-request triggers), with a
  read-only token, and only in this repository (forks run nothing). Signing secrets are used only in the build job.
- `generate-signing-key.yml` is removed: artifacts of a public repository are public, so a key must never be generated here.
- Version numbers are `0.3.(run + 200)` (versionCode `300 + run`) so every mirror build is newer than the
  original repository's builds and installs as an update. The package ID and the signing key are the same.

Signing: add two secrets from your private backup (Settings → Secrets and variables → Actions):
`UNWRITTEN_KEYSTORE_B64` (the keystore file as base64 text) and `UNWRITTEN_KEYSTORE_PASSWORD`.
`UNWRITTEN_KEY_ALIAS` (default `unwritten`) and `UNWRITTEN_KEY_PASSWORD` (default: the keystore password) are optional.
Without them the build refuses to publish an APK (its certificate must be SHA-256
`2f27c0abf5f3413b09af86f578de92d40c4e0719e45aaf152bade8584371768a`).
