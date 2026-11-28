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
- **Remote administration (v1.1)**
  - **Unified connection manager** — SSH, Mosh, Telnet, RDP and VNC profiles in folders; search, favorites, recent, live sessions/tunnels/transfers with reconnect/close.
  - **Terminal** — multiple simultaneous sessions in tabs (SSH, Mosh, Telnet), xterm-256color with alternate screen, mouse reporting (htop/mc), wide characters, automatic resize on rotation (sent to the server), full-screen mode, long-press select/copy/paste, expandable key toolbar (Esc/Ctrl/Alt/Tab/arrows/F1–F12/combos), Bluetooth/USB keyboards.
  - **Mosh** — native Kotlin implementation of the Mosh protocol (AES-128-OCB, SSP state sync over UDP, roaming between Wi-Fi and mobile data). Bootstraps `mosh-server` over SSH; clear error when it is missing. Local echo prediction is not implemented.
  - **Telnet** — RFC 854 client with BINARY/ECHO/SGA/TTYPE/NAWS negotiation, multiple sessions, unencrypted-protocol warning.
  - **VNC** — RFB 3.3/3.7/3.8 viewer: None/VNC password auth, ZRLE/Hextile/RRE/CopyRect/Raw, remote resolution change (ExtendedDesktopSize), fit/fill/1:1 scaling and pinch zoom, tap/double-tap/long-press/drag/two-finger scroll, keyboard + special keys, clipboard sync, quality indicator, auto-reconnect.
  - **SFTP file manager** — remote and local (Storage Access Framework) browsing, multi-file upload/download, progress/speed/ETA, pause/resume/cancel, large files, mkdir/rename/move/delete, transfer history, background transfers in a foreground service.
  - **SSH tunnels** — local (-L), remote (-R) and dynamic SOCKS5 (-D) rules saved per profile, start/stop/edit, status, auto-start, auto-reconnect.
  - **Port tester** — TCP and UDP, single ports, ranges and presets; Open/Closed/Filtered/Open|Filtered/Unknown with timing; reports.
  - **Power** — keep-screen-awake during sessions, optional background wake lock, interruption alerts, auto-reconnect, battery-optimization guidance.
- **Vault** — SQLCipher-encrypted database, Android Keystore AES-GCM secrets, biometric/PIN unlock, auto-lock, rotation reminders.

## RDP gateway
```
docker run -d --name guacd -p 4822:4822 guacamole/guacd
```
Set the gateway host/port in **Settings → RDP gateway**. Restrict port 4822 to trusted networks.

## Install
1. Download `SysAdminMobilePro-v1.1.0.apk` from the latest GitHub Release.
2. On the phone allow *Install unknown apps* for your browser/file manager, open the APK and install (Android 8.0+). It installs over v1.0 and keeps your data (database migration v1→v2).
3. Allow notifications when asked (transfer progress and interruption alerts).
4. Mosh needs `mosh` installed on the server and its UDP ports (default 60000–61000) open in the firewall. VNC needs a VNC server (TigerVNC, x11vnc, RealVNC with VNC password auth). RDP needs a guacd gateway (below).

## Testing
Every CI run starts real servers on the build machine (OpenSSH, mosh-server, inetutils telnetd, TigerVNC) and runs `app/src/test/.../IntegrationTest.kt` against them with the app's own protocol code: parallel SSH sessions, encrypted-key auth, htop/vim/nano/less/tmux rendering and resize, SFTP 48 MB upload/download with pause/resume, local/remote/SOCKS5 forwarding, TCP/UDP probes, Telnet NAWS, VNC auth + framebuffer + resolution change, Mosh session with socket roaming and resize.

## Build
GitHub Actions builds `SysAdminMobilePro-v1.1.0.apk` and `.aab` on every push to `main` (see Releases).

Release signing: add repository secrets `SIGNING_KEYSTORE_B64`, `SIGNING_STORE_PASSWORD`, `SIGNING_KEY_ALIAS`, `SIGNING_KEY_PASSWORD`. Without them the build is signed with the bundled development key in `signing/` (stable across builds, not for Play Store).

## Licenses
guacamole-common-js © The Apache Software Foundation, Apache License 2.0 (`app/src/main/assets/rdp/GUACAMOLE_LICENSE.txt`).
