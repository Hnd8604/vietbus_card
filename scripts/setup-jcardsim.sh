#!/usr/bin/env bash
# Cài jcardsim (đã vá) vào ~/.m2 và chép api_classic.jar vào lib/. Chạy một lần trên mỗi máy (Windows: dùng Git Bash).
#
# Vì sao phải vá: jcardsim sinh khóa bằng SecureRandomNullProvider không có seed, nên MỌI thẻ mô phỏng có cùng
# khóa riêng RSA và thẻ sao chép vẫn qua được xác thực. Bản vá cho nó dùng java.security.SecureRandom.
set -euo pipefail

JCARDSIM_COMMIT=caa8af2dc195f047fb4fc20efcfc0cbc12fd4be9
SDK_COMMIT=b8a59c0e76454a0c8542dc49cd8b442fa6fd100c
VERSION=3.0.5-vietbus
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

fetch() { # url commit dir
  git init -q "$3"
  git -C "$3" fetch -q --depth 1 "$1" "$2"
  git -C "$3" checkout -q FETCH_HEAD
}
echo "[1/3] Tải mã nguồn..."
fetch https://github.com/licel/jcardsim.git "$JCARDSIM_COMMIT" "$WORK/jcardsim"
fetch https://github.com/martinpaljak/oracle_javacard_sdks.git "$SDK_COMMIT" "$WORK/sdks"
export JC_CLASSIC_HOME="$WORK/sdks/jc305u3_kit"
mkdir -p "$ROOT/lib"
cp "$JC_CLASSIC_HOME/lib/api_classic.jar" "$ROOT/lib/api_classic.jar"

cat > "$WORK/jcardsim/src/main/java/com/licel/jcardsim/crypto/SecureRandomNullProvider.java" <<'JAVA'
package com.licel.jcardsim.crypto;

import java.security.SecureRandom;
import java.security.SecureRandomSpi;

/** VietBus patch: delegates to the JDK SecureRandom so every simulated card gets its own key pair. */
class SecureRandomNullProvider extends SecureRandom {

    public SecureRandomNullProvider() {
        super(new SecureRandomSpi() {
            @Override
            protected void engineSetSeed(byte[] seed) {
                // the JDK SecureRandom seeds itself
            }
            @Override
            protected void engineNextBytes(byte[] out) {
                new SecureRandom().nextBytes(out);
            }
            @Override
            protected byte[] engineGenerateSeed(int len) {
                return new SecureRandom().generateSeed(len);
            }
        }, null);
    }
}
JAVA

echo "[2/3] Build jcardsim..."
cd "$WORK/jcardsim"
mvn -q -B initialize          # cài api_classic 3.0.5 vào ~/.m2
mvn -q -B package -DskipTests -Djava.version=1.8 > "$WORK/build.log" 2>&1 || { tail -30 "$WORK/build.log"; exit 1; }

echo "[3/3] Cài vào ~/.m2..."
cd "$WORK"
mvn -q -B org.apache.maven.plugins:maven-install-plugin:3.1.1:install-file \
  -Dfile="$WORK/jcardsim/target/jcardsim-3.0.5-SNAPSHOT.jar" \
  -DgroupId=com.licel -DartifactId=jcardsim -Dversion=$VERSION -Dpackaging=jar -DgeneratePom=true
echo "Xong: com.licel:jcardsim:$VERSION"
