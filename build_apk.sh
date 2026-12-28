#!/usr/bin/env bash
set -euo pipefail

IMAGE_NAME="amr-sip-android-builder"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

echo "[1/3] Building Docker builder image (${IMAGE_NAME})..."
docker build -t "${IMAGE_NAME}" "${SCRIPT_DIR}"

echo "[2/3] Building tailscale-bridge.aar + Android Debug APK..."
docker run --rm \
  --network host \
  -v "${SCRIPT_DIR}:/workspace" \
  -v amr-go-cache:/root/go/pkg/mod \
  -v amr-gradle-cache:/root/.gradle \
  "${IMAGE_NAME}" \
  bash -lc '
    set -euo pipefail
    mkdir -p app/libs
    cd tailscale-bridge
    go vet ./...
    gomobile bind -v -target=android/arm64,android/arm,android/amd64 -androidapi=26 -o ../app/libs/tailscale-bridge.aar ./tsbridge
    cd /workspace
    gradle --no-daemon assembleDebug
  '

echo "[3/3] Done! Output APK:"
ls -lh "${SCRIPT_DIR}/app/build/outputs/apk/debug/app-debug.apk"
