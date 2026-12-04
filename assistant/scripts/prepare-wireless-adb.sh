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
fetch_revision "$dir/spake2-c" https://github.com/MuntashirAkon/spake2-c.git 0d15933e5ba3e662cb01245a7ac0dc9fca3eac31
src="$dir/libadb/libadb/src/main/java/io/github/muntashirakon/adb"
out="$dir/java/io/github/muntashirakon/adb"
for f in AndroidPubkey ByteArrayNoThrowOutputStream KeyPair PairingAuthCtx PairingConnectionCtx SslUtils StringCompat; do cp "$src/$f.java" "$out/"; done
# Use the actual Android JNI implementation, not the incomplete pure-Java port.
rm -rf "$dir/spake-java" "$dir/native"
mkdir -p "$dir/native"
cp -R "$dir/spake2/android/src/main/java/." "$dir/java/"
cp "$dir/spake2/android/src/main/cpp/spake2_jni.cpp" "$dir/native/"
cp "$dir/spake2-c/"{spake2.c,sha512.c,ed25519.h,curve25519_32.h} "$dir/native/"
cp -R "$dir/spake2-c/include" "$dir/native/"
cp "$root/scripts/quest-secure-zero.h" "$dir/native/include/"
cp "$dir/spake2-c/LICENSE" "$dir/assets/adb-notices/spake2-c-LICENSE.txt"
python3 - "$dir" <<'NATIVE_PATCH'
from pathlib import Path
import sys
root=Path(sys.argv[1])
def change(s,a,b):
    if a not in s: raise SystemExit("Unexpected upstream native SPAKE2 source")
    return s.replace(a,b,1)
p=root/"native/spake2.c"
s=p.read_text()
s=change(s,'#include "ed25519.h"','#include "ed25519.h"\n#include <sys/random.h>\n#include <errno.h>')
s=change(s,"  for (int i = 0; i < 64; ++i) {\n      private_tmp[i] = rand();\n  }",'''  // Never use the upstream predictable rand() generator for PAKE secrets.
  size_t filled = 0;
  while (filled < sizeof(private_tmp)) {
    ssize_t count = getrandom(private_tmp + filled, sizeof(private_tmp) - filled, 0);
    if (count < 0 && errno == EINTR) continue;
    if (count <= 0) { explicit_bzero(private_tmp, sizeof(private_tmp)); return 0; }
    filled += (size_t)count;
  }''')
s=change(s,"  memcpy(ctx->private_key, private_tmp, sizeof(ctx->private_key));","  memcpy(ctx->private_key, private_tmp, sizeof(ctx->private_key));\n  explicit_bzero(private_tmp, sizeof(private_tmp));")
s=change(s,"  free(ctx->their_name);\n  free(ctx);","  free(ctx->their_name);\n  explicit_bzero(ctx, sizeof(*ctx));\n  free(ctx);")
s=change(s,"  ctx->my_name_len = my_name_len;","  if (!ctx->my_name) { free(ctx); return NULL; }\n  ctx->my_name_len = my_name_len;")
s=change(s,"  ctx->their_name_len = their_name_len;","  if (!ctx->their_name) { free(ctx->my_name); free(ctx); return NULL; }\n  ctx->their_name_len = their_name_len;")
s=change(s,"  ctx->state = spake2_state_msg_generated;","  ctx->state = spake2_state_msg_generated;\n  explicit_bzero(password_tmp, sizeof(password_tmp));\n  explicit_bzero(&sha, sizeof(sha));")
s=change(s,"  ctx->state = spake2_state_key_generated;","  ctx->state = spake2_state_key_generated;\n  explicit_bzero(key, sizeof(key));\n  explicit_bzero(dh_shared_encoded, sizeof(dh_shared_encoded));\n  explicit_bzero(&dh_shared, sizeof(dh_shared));\n  explicit_bzero(&sha, sizeof(sha));")
s=s.replace("explicit_bzero(", "quest_secure_zero(")
s=change(s,'#include <errno.h>', '#include <errno.h>\n#include "quest-secure-zero.h"')
p.write_text(s)
p=root/"native/spake2_jni.cpp"
s=p.read_text()
s=change(s,"#include <jni.h>","#include <jni.h>\n#include <stdint.h>\n#include <string.h>")
s=change(s,"        SPAKE2_CTX_free(ctx);\n        return nullptr;","        // Context ownership remains with Java.\n        return nullptr;")
s=change(s,"        SPAKE2_CTX_free(ctx);\n        return nullptr;","        // Context ownership remains with Java.\n        explicit_bzero(key_material, sizeof(key_material));\n        return nullptr;")
s=change(s,"    env->SetByteArrayRegion(outKey, 0, key_material_len, (jbyte *) key_material);","    if (outKey != nullptr) env->SetByteArrayRegion(outKey, 0, key_material_len, (jbyte *) key_material);\n    explicit_bzero(key_material, sizeof(key_material));")
s=change(s,"    env->ReleaseByteArrayElements(password, pswd, 0);","    env->ReleaseByteArrayElements(password, pswd, JNI_ABORT);")
s=s.replace("explicit_bzero(", "quest_secure_zero(")
s=change(s,"#include <string.h>", '#include <string.h>\n#include "quest-secure-zero.h"')
p.write_text(s)
p=root/"java/io/github/muntashirakon/crypto/spake2/Spake2Context.java"
s=p.read_text()
s=change(s,"        mIsDestroyed = true;\n        destroy(mCtx);","        if (mIsDestroyed) return;\n        mIsDestroyed = true;\n        java.util.Arrays.fill(mMyMsg, (byte) 0);\n        destroy(mCtx);")
p.write_text(s)
NATIVE_PATCH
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
# Do not retain TLS exporter or composed password bytes after initialization.
s=change(s,"        PairingAuthCtx pairingAuthCtx = PairingAuthCtx.createAlice(passwordBytes);",'''        PairingAuthCtx pairingAuthCtx;
        try { pairingAuthCtx = PairingAuthCtx.createAlice(passwordBytes); }
        finally { Arrays.fill(passwordBytes, (byte)0); Arrays.fill(keyMaterial, (byte)0); }''')
p.write_text(s)
p=out/"PairingAuthCtx.java"
s=p.read_text()
s=change(s,"            return null;\n        }\n    }\n\n    @VisibleForTesting","            spake25519.destroy();\n            return null;\n        }\n    }\n\n    @VisibleForTesting")
s=change(s,"            return null;\n        }\n    }\n\n    private PairingAuthCtx","            spake25519.destroy();\n            return null;\n        }\n    }\n\n    private PairingAuthCtx")
s=change(s,"        hkdf.generateBytes(mSecretKey, 0, mSecretKey.length);","        try { hkdf.generateBytes(mSecretKey, 0, mSecretKey.length); }\n        finally { Arrays.fill(keyMaterial, (byte)0); }")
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
SPAKE2 JNI wrapper: https://github.com/MuntashirAkon/spake2-java/tree/7615ddd680b990e14513ebb66eac4cb0dbf82464 (LGPL-3.0).
SPAKE2 native implementation: https://github.com/MuntashirAkon/spake2-c/tree/0d15933e5ba3e662cb01245a7ac0dc9fca3eac31 (LGPL-3.0; upstream file-level notices apply). Compiled as a separate shared library. Source patches are in assistant/scripts/prepare-wireless-adb.sh: OS CSPRNG, zeroization and JNI context ownership corrections.
Local changes: assistant/scripts/prepare-wireless-adb.sh. Local-only pairing, socket deadlines, safe cleanup, explicit public Conscrypt TLS provider and removal of peer identifier logging.
NOTICE
