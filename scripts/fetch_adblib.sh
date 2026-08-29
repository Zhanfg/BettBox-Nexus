#!/usr/bin/env bash
set -euo pipefail

DEST="app/src/main/java/com/cgutman/adblib"
BASE="https://raw.githubusercontent.com/KhunHtetzNaing/ADB-OTG/master/adblib/src/main/java/com/cgutman/adblib"
mkdir -p "$DEST"

files=(
  AdbBase64.java
  AdbChannel.java
  AdbConnection.java
  AdbCrypto.java
  AdbMessage.java
  AdbProtocol.java
  AdbStream.java
  UsbChannel.java
)

for file in "${files[@]}"; do
  echo "Fetching $file"
  curl --fail --silent --show-error --location "$BASE/$file" --output "$DEST/$file"
done

echo "ADB host sources ready."
