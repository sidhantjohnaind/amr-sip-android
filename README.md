# AMR SIP Android Client (with Built-in Tailscale)

A standalone Android SIP softphone built for [JioFiber SIP B2BUA (`sipserver`)](https://github.com/sidhantjohnaind/sipserver), combining **PJSIP 2.15.1 + OpenCORE AMR-NB** with an embedded **userspace Tailscale (`tsnet`)** client and symmetric SIP/RTP relay.

---

## 📸 Screenshots

<p align="center">
  <img src="docs/screenshots/dialer.png" width="240" alt="AMR SIP Dialer" />
  &nbsp;&nbsp;
  <img src="docs/screenshots/settings-lines.png" width="240" alt="AMR SIP Lines & Reliability Settings" />
  &nbsp;&nbsp;
  <img src="docs/screenshots/settings-tailscale.png" width="240" alt="AMR SIP Built-in Tailscale Settings" />
</p>

---

## 📲 Install APK (Android 8.0+)

- [**⬇️ Download `AMR-SIP-v1.0.1.apk`**](https://github.com/sidhantjohnaind/amr-sip-android/releases/latest/download/AMR-SIP-v1.0.1.apk)
- Or browse all versions on the [Releases page](https://github.com/sidhantjohnaind/amr-sip-android/releases/latest).

> Install the APK on your Android device (allow "Install unknown apps" if prompted). Includes native libraries for `arm64-v8a`, `armeabi-v7a`, and `x86_64`.

---

## ✨ Features

- **Modern OLED Material 3 UI**: Sculpted pill dialpad with haptic spring feedback, smart line/Tailscale status banner, quick **Network & Lines** bottom sheet, radial-glow active call screen, and filterable monospace **Logs** console (`All` / `SIP` / `RTP` / `TS` / `Err`).
- **Built-in Tailscale (`tsnet`)**: Connects directly to your Tailnet in userspace — no separate Tailscale Android app required and no `VpnService` slot conflict.
- **Device Login (Browser) or Auth Key**: Sign in interactively via Chrome Custom Tab (no 90-day expiring auth key required) or paste a `tskey-auth-...` key.
- **Tailnet Peer Picker**: Lists online Tailnet peers so you can tap your `sipserver` machine to auto-fill its `100.x.y.z` IP.
- **Multiple Parallel SIP Accounts**: Per-account Tailscale ON/OFF toggle and priority ordering (`#1 → #2 → #3`) with automatic failover.
- **Native OpenCORE AMR-NB (`AMR/8000`)**: Uses the Jio IMS patched AMR-NB codec (octet-aligned Mode 7, VAD disabled, 8 kHz native clock) prioritized above `PCMA`/`PCMU`.
- **Two-Way Symmetric SIP + RTP/RTCP Relay**: Automatically rewrites private/LAN SDP `c=` IPs (e.g., `192.168.x.x`) to the peer's `100.x.y.z` Tailscale IP and symmetrically latches outbound RTP onto the observed peer source address.
- **Contacts, Photos, Favorites & Call History**: Phone Contacts integration with real cached contact photos (`PHOTO_THUMBNAIL_URI`), Speed Dial carousel, haptic A–Z scrubber, T9 search, and grouped Phone + SIP Recents with inline actions.
- **System Call Mode**: Android Telecom `ConnectionService`, direct `AudioManager.setCommunicationDevice` speaker/earpiece routing on Android 12+, AudioFocus music pause/resume, `CallStyle` notifications, outgoing ringback tone, call closing tone, Bluetooth support, and an optional quiet background keep-alive notification with custom waveform icon & wake lock.
- **On-Device Security**: SIP passwords and Tailscale auth keys are encrypted at rest with **Android Keystore AES/GCM** (`allowBackup="false"`), and SIP `Authorization` headers are redacted from in-app logs.

---

## Quick Setup

1. Install **`AMR-SIP-v1.0.1.apk`** from the link above.
2. Open **Settings (⚙️) → Tailscale**, choose **Device Login (Browser)** (recommended), tap **Start Tailscale**, and tap **Open Tailscale Login**.
3. Once Tailscale shows **`Connected`**, add your `sipserver` account under **Lines** (or tap your online peer on the Tailscale tab to pre-fill its `100.x.y.z` IP):
   - **Port**: `5061` (UDP)
   - **Tailscale**: `ON` (for Tailnet IP) or `OFF` (for direct LAN)
   - **Username / Password**: your `sipserver` SIP credentials
4. *(Optional)* Open **Settings (⚙️) → Lines → Battery Optimization** and set **Unrestricted** so Android Doze won't interrupt background SIP or Tailscale connections.

---

## Testing Server (`tools/sip_test_server.py`)

Includes a standalone zero-dependency Python SIP + AMR-NB RTP test server (uses system `libopencore-amrnb.so` via `ctypes` when available) for verifying incoming & outgoing audio without touching production `sipserver`:

```bash
python3 tools/sip_test_server.py --sip-port 5070 --web-port 5071
```

- **Outgoing tests**: dial `1000` (Echo), `2000` (Continuous tone), `3000` (Record 3s & replay), or `4000` (Force `PCMA/8000`).
- **Incoming tests & live speech RMS dashboard**: open `http://<host>:5071`.

---

## Build from Source (Linux + Docker)

1. Copy `third_party/pjproject-2.15.1` and `third_party/opencore-amr` from [`sipserver`](https://github.com/sidhantjohnaind/sipserver) into `third_party/`.
2. Run:
   ```bash
   chmod +x build_apk.sh
   ./build_apk.sh
   ```
   The compiled APK will be at `app/build/outputs/apk/debug/app-debug.apk`.
