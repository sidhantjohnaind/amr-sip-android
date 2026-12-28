# AMR SIP Android Client (with Built-in Tailscale)

A standalone Android SIP softphone built for [JioFiber SIP B2BUA (`sipserver`)](https://github.com/sidhantjohnaind/sipserver), combining **PJSIP 2.15.1 + OpenCORE AMR-NB** with an embedded **userspace Tailscale (`tsnet`)** client and symmetric SIP/RTP relay.

---

## 📲 Install APK (Android 8.0+)

- [**⬇️ Download `AMR-SIP-v1.0.0.apk`**](https://github.com/sidhantjohnaind/amr-sip-android/releases/latest/download/AMR-SIP-v1.0.0.apk)
- Or browse all versions on the [Releases page](https://github.com/sidhantjohnaind/amr-sip-android/releases/latest).

> Install the APK on your Android device (allow "Install unknown apps" if prompted). Includes native libraries for `arm64-v8a`, `armeabi-v7a`, and `x86_64`.

---

## ✨ Features

- **Built-in Tailscale (`tsnet`)**: Connects directly to your Tailnet in userspace — no separate Tailscale Android app required and no `VpnService` slot conflict.
- **Device Login (Browser) or Auth Key**: Sign in interactively via Chrome Custom Tab (no 90-day expiring auth key required) or paste a `tskey-auth-...` key.
- **Tailnet Peer Picker**: Lists online Tailnet peers so you can tap your `sipserver` machine to auto-fill its `100.x.y.z` IP.
- **Multiple Parallel SIP Accounts**: Per-account Tailscale ON/OFF toggle and priority ordering (`#1 → #2 → #3`) with automatic failover.
- **Native OpenCORE AMR-NB (`AMR/8000`)**: Uses the Jio IMS patched AMR-NB codec (octet-aligned Mode 7, VAD disabled) prioritized above `PCMA`/`PCMU`.
- **Transparent SIP + Symmetric RTP/RTCP Relay**: Rewrites SIP `Via`/`Contact`/`From`/`To` and SDP `c=`/`o=`/`a=rtcp:` headers and relays bidirectional UDP SIP & RTP over `tsnet`.
- **Contacts, Favorites & Call History**: Phone Contacts integration with Favorites quick-dial bar, A–Z fast-scroll, T9 search, and merged Phone + SIP Recents.
- **System Call Mode**: Android Telecom `ConnectionService`, AudioFocus music pause/resume, `CallStyle` notifications, outgoing ringback tone, call closing tone, Bluetooth support, and **no constant idle status bar notification** (optional keep-alive toggle available).
- **On-Device Security**: SIP passwords and Tailscale auth keys are encrypted at rest with **Android Keystore AES/GCM** (`allowBackup="false"`), and SIP `Authorization` headers are redacted from in-app logs.

---

## Quick Setup

1. Install **`AMR-SIP-v1.0.0.apk`** from the link above.
2. Open **Settings (⚙️) → Tailscale**, choose **Device Login (Browser)** (recommended), tap **Start Tailscale**, and tap **Open Tailscale Login**.
3. Once Tailscale shows **`Status: Running`**, add your `sipserver` account under **Accounts** (or tap your online peer on the Tailscale tab to pre-fill its `100.x.y.z` IP):
   - **Port**: `5061` (UDP)
   - **Tailscale**: `ON` (for Tailnet IP) or `OFF` (for direct LAN)
   - **Username / Password**: your `sipserver` SIP credentials

---

## Build from Source (Linux + Docker)

1. Copy `third_party/pjproject-2.15.1` and `third_party/opencore-amr` from [`sipserver`](https://github.com/sidhantjohnaind/sipserver) into `third_party/`.
2. Run:
   ```bash
   chmod +x build_apk.sh
   ./build_apk.sh
   ```
   The compiled APK will be at `app/build/outputs/apk/debug/app-debug.apk`.
