#!/usr/bin/env bash
# Builds cloudflared for Android (arm64) with a small DNS patch and drops it into
# app/src/main/jniLibs/arm64-v8a/libcloudflared.so, where Android installs it as an executable.
#
# Why build it: the official linux-arm64 binary is pure Go, and Go cannot resolve DNS on Android
# (there is no /etc/resolv.conf, so it asks 127.0.0.1:53). zz_android_dns.go makes it use the
# servers the app passes in CLOUDFLARED_DNS instead.
#
# Needs: git, Go (any recent version; GOTOOLCHAIN=auto fetches the one cloudflared asks for).
set -euo pipefail
VERSION="${1:-2026.12.1}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
git clone --depth 1 --branch "$VERSION" https://github.com/cloudflare/cloudflared "$WORK/cloudflared"
cp "$ROOT/tools/cloudflared/zz_android_dns.go" "$WORK/cloudflared/cmd/cloudflared/"
mkdir -p "$ROOT/app/src/main/jniLibs/arm64-v8a"
(cd "$WORK/cloudflared" && GOTOOLCHAIN=auto GOOS=linux GOARCH=arm64 CGO_ENABLED=0 \
  go build -mod=readonly -trimpath \
  -ldflags="-s -w -X main.Version=${VERSION}-phonemcp" \
  -o "$ROOT/app/src/main/jniLibs/arm64-v8a/libcloudflared.so" ./cmd/cloudflared)
echo "Built $(du -h "$ROOT/app/src/main/jniLibs/arm64-v8a/libcloudflared.so" | cut -f1) cloudflared $VERSION"
