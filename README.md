# SysAdmin Mobile Pro

Native Android (Kotlin, Jetpack Compose, Material 3) operations app for system administrators, network engineers and security teams.

## Features
- **Folder-based session management** — unlimited folders/subfolders, colors, tags, favorites, search/sort, duplicate/move, per-folder workspace (SSH, RDP, network, security, reports, notes, terminal logs, activity).
- **SSH** — SSHJ client, password / private-key (encrypted keys supported) auth, host-key verification (TOFU with change warnings), tabs, split view on tablets, xterm-256color emulator, extra-keys row, external keyboard support, pinch-zoom font, copy/paste, command history, reconnect, idle timeout, encrypted session logs.
- **RDP** — real Remote Desktop through an Apache Guacamole `guacd` gateway (FreeRDP inside): touchpad/touchscreen mouse, soft keyboard, Ctrl+Alt+Del/Win keys, clipboard both ways, full screen, multiple sessions, NLA/TLS options.
- **Network tools** — ping (IPv4/IPv6), traceroute, MTR, DNS (A/AAAA/MX/TXT/CNAME/NS/SOA/PTR/CAA/SRV/DNSKEY), port test, HTTP(S) test, SSL certificate checker, public/local IP, subnet & CIDR calculators.
- **Cybersecurity toolkit** — asset inventory with explicit authorization scope, credentialed Linux checks over SSH (sshd, firewall, auth policy, patch status, server hardening), RDP NLA probe, TLS, security headers, DNS security (SPF/DMARC/CAA/DNSSEC), rate-limited port & service audit, Nessus/OpenVAS/CSV/JSON import, NVD CVE lookup, CVSS severity, remediation tracking.
- **Reports** — PDF, XLSX, CSV, JSON, HTML for connections, folders, diagnostics, assessments, vulnerabilities, inventory; branding, logo, date range, executive summary, signature block; Android share sheet.
- **Backup** — per-folder ZIP export/import (merge/replace, duplicate detection, validation), optional AES-256 password encryption; secrets are never exported.
- **Vault** — SQLCipher-encrypted database, Android Keystore AES-GCM secrets, biometric/PIN unlock, auto-lock, rotation reminders.

## RDP gateway
```
docker run -d --name guacd -p 4822:4822 guacamole/guacd
```
Set the gateway host/port in **Settings → RDP gateway**. Restrict port 4822 to trusted networks.

## Build
GitHub Actions builds `SysAdminMobilePro-v1.0.0.apk` and `.aab` on every push to `main` (see Releases).

Release signing: add repository secrets `SIGNING_KEYSTORE_B64`, `SIGNING_STORE_PASSWORD`, `SIGNING_KEY_ALIAS`, `SIGNING_KEY_PASSWORD`. Without them the build is signed with the bundled development key in `signing/` (stable across builds, not for Play Store).

## Licenses
guacamole-common-js © The Apache Software Foundation, Apache License 2.0 (`app/src/main/assets/rdp/GUACAMOLE_LICENSE.txt`).
