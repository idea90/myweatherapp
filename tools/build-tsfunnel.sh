#!/usr/bin/env bash
# Builds the Tailscale Funnel helper (tools/tsfunnel) for Android arm64 into
# app/src/main/jniLibs/arm64-v8a/libtsfunnel.so, where Android installs it as an executable.
# Needs Go (any recent version; GOTOOLCHAIN=auto fetches the one go.mod asks for).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
mkdir -p "$ROOT/app/src/main/jniLibs/arm64-v8a"
(cd "$ROOT/tools/tsfunnel" && GOTOOLCHAIN=auto GOOS=linux GOARCH=arm64 CGO_ENABLED=0 \
  go build -trimpath -ldflags="-s -w" \
  -o "$ROOT/app/src/main/jniLibs/arm64-v8a/libtsfunnel.so" .)
echo "Built $(du -h "$ROOT/app/src/main/jniLibs/arm64-v8a/libtsfunnel.so" | cut -f1) tsfunnel"
