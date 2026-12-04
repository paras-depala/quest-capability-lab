#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
dir="$root/build/wireless-adb"
rm -rf "$dir/java" "$dir/assets"
mkdir -p "$dir/java/io/github/muntashirakon/adb" "$dir/assets/adb-notices"
fetch_revision() {
  local dest="$1" url="$2" revision="$3"
  mkdir -p "$dest"
  if [ ! -d "$dest/.git" ]; then git -C "$dest" init -q; fi
  if ! git -C "$dest" cat-file -e "$revision^{commit}" 2>/dev/null; then
    git -C "$dest" -c protocol.file.allow=never fetch --no-tags --depth=1 "$url" "$revision"
  fi
  git -C "$dest" checkout --detach --force "$revision"
  git -C "$dest" clean -fdx
  test "$(git -C "$dest" rev-parse HEAD)" = "$revision"
}
fetch_revision "$dir/libadb" https://github.com/MuntashirAkon/libadb-android.git c849886ebc6d48e7b46d967e78a6bb65c90c3b74
fetch_revision "$dir/spake2" https://github.com/MuntashirAkon/spake2-java.git 7615ddd680b990e14513ebb66eac4cb0dbf82464
src="$dir/libadb/libadb/src/main/java/io/github/muntashirakon/adb"
out="$dir/java/io/github/muntashirakon/adb"
for f in AndroidPubkey ByteArrayNoThrowOutputStream KeyPair PairingAuthCtx PairingConnectionCtx SslUtils StringCompat; do cp "$src/$f.java" "$out/"; done
rm -rf "$dir/spake-java"
mkdir -p "$dir/spake-java"
cp -R "$dir/spake2/java/src/main/java/." "$dir/spake-java/"
cp "$dir/libadb/COPYING" "$dir/assets/adb-notices/libadb-COPYING.txt"
cp -R "$dir/libadb/LICENSES" "$dir/assets/adb-notices/libadb-LICENSES"
cp "$dir/spake2/LICENSE" "$dir/assets/adb-notices/spake2-LICENSE.txt"
python3 - "$out" <<'PY'
import sys
from pathlib import Path
out=Path(sys.argv[1])
def change(s,a,b):
    if a not in s: raise SystemExit("Upstream pairing source changed")
    return s.replace(a,b,1)
p=out/"PairingConnectionCtx.java"
s=p.read_text()
s=change(s,"    private DataInputStream mInputStream;","    private String diagnosticStage = \"PAIRING_INIT\";\n    public String getDiagnosticStage() { return diagnosticStage; }\n    private DataInputStream mInputStream;")
s=change(s,"    private DataInputStream mInputStream;","    private Socket mSocket;\n    private DataInputStream mInputStream;")
s=change(s,"            socket = new Socket(mHost, mPort);",'''            if (!"127.0.0.1".equals(mHost)) throw new IOException("Only local pairing is allowed");
            socket = new Socket();
            mSocket = socket;
            socket.connect(new java.net.InetSocketAddress(mHost, mPort), 5000);
            socket.setSoTimeout(10000);''')
s=change(s,"        sslSocket.startHandshake();","        mSocket = sslSocket;\n        sslSocket.setSoTimeout(10000);\n        sslSocket.startHandshake();")
s=change(s,"        Log.d(TAG, theirPeerInfo.toString());","        // Do not log peer identifiers.")
s=change(s,"            socket.connect(new java.net.InetSocketAddress", "            diagnosticStage = \"TCP_CONNECT\";\n            socket.connect(new java.net.InetSocketAddress")
s=change(s,"        SSLSocket sslSocket =","        diagnosticStage = \"TLS_HANDSHAKE\";\n        SSLSocket sslSocket =")
s=change(s,"        byte[] keyMaterial = exportKeyingMaterial", "        diagnosticStage = \"TLS_EXPORTER\";\n        byte[] keyMaterial = exportKeyingMaterial")
s=change(s,"        PairingAuthCtx pairingAuthCtx = PairingAuthCtx.createAlice", "        diagnosticStage = \"SPAKE2_INIT\";\n        PairingAuthCtx pairingAuthCtx = PairingAuthCtx.createAlice")
s=change(s,"                    if (!doExchangeMsgs())", "                    diagnosticStage = \"SPAKE2\";\n                    if (!doExchangeMsgs())")
s=change(s,"                    if (!doExchangePeerInfo())", "                    diagnosticStage = \"PEER_INFO\";\n                    if (!doExchangePeerInfo())")
start=s.index("        try {\n            mInputStream.close();",s.index("    public void close()"))
end=s.index("\n    }",start)
s=s[:start]+'''        try {
            if (mSocket != null) mSocket.close();
        } catch (IOException ignore) {}
        if (mPairingAuthCtx != null) mPairingAuthCtx.destroy();'''+s[end:]
# Require the public custom Conscrypt exporter, never hidden platform APIs.
start=s.index("        try {",s.index("    private byte[] exportKeyingMaterial"))
end=s.index("\n    }",start)
s=s[:start]+'''        return org.conscrypt.Conscrypt.exportKeyingMaterial(sslSocket, EXPORTED_KEY_LABEL, null, length);'''+s[end:]
p.write_text(s)
p=out/"SslUtils.java"
s=p.read_text()
start=s.index("        if (sslContext != null)")
end=s.index("        sslContext.init",start)
s=s[:start]+'''        SSLContext sslContext = SSLContext.getInstance("TLSv1.3", org.conscrypt.Conscrypt.newProvider());
'''+s[end:]
p.write_text(s)
PY
cat > "$dir/assets/adb-notices/SOURCE.txt" <<'NOTICE'
Pairing implementation: https://github.com/MuntashirAkon/libadb-android/tree/c849886ebc6d48e7b46d967e78a6bb65c90c3b74 (Apache-2.0 option; individual notices retained).
SPAKE2 Java: https://github.com/MuntashirAkon/spake2-java/tree/7615ddd680b990e14513ebb66eac4cb0dbf82464 (LGPL-3.0). Corresponding source is available at that revision; it is compiled as a separate Java library in this project.
Local changes: assistant/scripts/prepare-wireless-adb.sh. Local-only pairing, socket deadlines, safe cleanup, explicit public Conscrypt TLS provider and removal of peer identifier logging.
NOTICE
