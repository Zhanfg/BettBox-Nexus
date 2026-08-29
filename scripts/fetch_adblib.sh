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

# Upstream throws FileNotFoundException on the very first launch because no ADB
# keypair exists yet. Make loadAdbKeyPair return null for the missing-key case so
# the app can generate and persist a fresh keypair normally.
python3 - <<'PY'
from pathlib import Path
p = Path("app/src/main/java/com/cgutman/adblib/AdbCrypto.java")
s = p.read_text()
needle = "\tpublic static AdbCrypto loadAdbKeyPair(AdbBase64 base64, File privateKey, File publicKey) throws IOException, NoSuchAlgorithmException, InvalidKeySpecException\n\t{\n\t\tAdbCrypto crypto = new AdbCrypto();"
replacement = "\tpublic static AdbCrypto loadAdbKeyPair(AdbBase64 base64, File privateKey, File publicKey) throws IOException, NoSuchAlgorithmException, InvalidKeySpecException\n\t{\n\t\tif (!privateKey.exists() || !publicKey.exists()) return null;\n\t\tAdbCrypto crypto = new AdbCrypto();"
if needle not in s:
    raise SystemExit("AdbCrypto patch point not found")
p.write_text(s.replace(needle, replacement, 1))
PY

echo "ADB host sources ready."
