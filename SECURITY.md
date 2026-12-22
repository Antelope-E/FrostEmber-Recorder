# Security Policy

## Scope & Storage

- **No network permission**: [`app/src/main/AndroidManifest.xml`](app/src/main/AndroidManifest.xml) does not declare `INTERNET` or `ACCESS_NETWORK_STATE`. Recording, encoding, and storage run locally on the device.
- **Backup allowlist**: [`app/src/main/res/xml/backup_rules.xml`](app/src/main/res/xml/backup_rules.xml) and [`app/src/main/res/xml/data_extraction_rules.xml`](app/src/main/res/xml/data_extraction_rules.xml) include only `datastore/` preferences. Unsaved temporary recordings under `unsaved_recordings/` and other app files are excluded from backup and device transfer.
- **Local video storage**: On Android 10 (API 29) and above, finished videos are written to `Movies/FrostEmber` via MediaStore without storage permissions.

## Supported Versions

| Version | Supported |
| --- | --- |
| `1.0.x` | Yes |

## Reporting a Vulnerability

Please do not post sensitive details or reproduction secrets in a public issue.

1. Use **GitHub Private Vulnerability Reporting** in the repository's **Security** tab (`Advisories` → `Report a vulnerability`), if enabled.
2. Otherwise, open a minimal [GitHub Issue](https://github.com/Antelope-E/FrostEmber-Recorder/issues) asking for a private channel without attaching private recordings, credentials, or sensitive logs.

## Verifying Release APKs

Official APKs and `.sha256` files are published on [GitHub Releases](https://github.com/Antelope-E/FrostEmber-Recorder/releases).

### SHA-256 Checksum

**Linux / macOS:**

```bash
sha256sum -c FrostEmber-Recorder-v1.0.0.apk.sha256
```

**Windows (PowerShell):**

```powershell
Get-FileHash -Algorithm SHA256 -LiteralPath .\FrostEmber-Recorder-v1.0.0.apk
Get-Content -LiteralPath .\FrostEmber-Recorder-v1.0.0.apk.sha256
```

### APK Signature Verification

```bash
apksigner verify --verbose FrostEmber-Recorder-v1.0.0.apk
```

Confirm exit code `0`, `Verifies`, and valid v2/v3 signature verification.
