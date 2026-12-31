# Security Policy

## Reporting a Vulnerability

If you discover a security vulnerability in CopyFi, please avoid opening a public issue with exploit details. Instead, contact the repository maintainer privately via GitHub security advisories or email (`omkarnarveer07@gmail.com`) with reproduction steps and impact.

## Security Model

- **Local Network Transport**: CopyFi communicates directly between peers over dynamic local RFC1918 IPv4 addresses (Wi-Fi / hotspot). Because arbitrary LAN IPs cannot be statically pinned in Android's `domain-config`, cleartext HTTP is permitted at the transport configuration layer (`network_security_config.xml`).
- **Application-Layer Encryption**: Paired CopyFi-to-CopyFi sessions establish keys with RFC 3526 Group 14 **DH-2048** + **HKDF-SHA256**, verified visually via a 6-digit **SAS code**. Requests are signed with **HMAC-SHA256**, and file payloads are encrypted in **AES-256-GCM** blocks when encryption is enabled (on by default).
- **Backup Isolation**: `android:allowBackup="false"`, `backup_rules.xml`, and `data_extraction_rules.xml` exclude local files so device identity, PINs, and paired session keys are not uploaded to cloud backups or cloned to other devices.
- **Secrets Handling**: Never commit release keystores (`*.jks`, `*.keystore`), `keystore.properties`, or `local.properties`.
