#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
MODULE_DIR="$ROOT_DIR/module"
DIST_DIR="$ROOT_DIR/dist"
MIHOMO_BIN="${1:-}"

VERSION="$(awk -F= '/^version=/{print $2; exit}' "$MODULE_DIR/module.prop")"
OUT_ZIP="$DIST_DIR/TProxyMeta-module-v${VERSION}.zip"

mkdir -p "$DIST_DIR"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

cp -R "$MODULE_DIR"/* "$TMP_DIR/"

if [ -n "$MIHOMO_BIN" ]; then
  if [ ! -f "$MIHOMO_BIN" ]; then
    echo "Mihomo binary not found: $MIHOMO_BIN" >&2
    exit 1
  fi
  mkdir -p "$TMP_DIR/bin"
  cp "$MIHOMO_BIN" "$TMP_DIR/bin/mihomo"
  chmod 755 "$TMP_DIR/bin/mihomo"
fi

rm -f "$OUT_ZIP"
(cd "$TMP_DIR" && zip -qr "$OUT_ZIP" .)
echo "Built module archive: $OUT_ZIP"
