#!/usr/bin/env bash
# Khởi động ứng dụng Desktop. Đổi Backend bằng biến môi trường BACKEND_URL.
set -euo pipefail
cd "$(dirname "$0")"
jar=desktop/target/vietbus-desktop.jar
[ -f "$jar" ] || mvn -q -B package -DskipTests -pl desktop -am
opens=()
for p in security math util util.concurrent.atomic lang nio; do
  opens+=(--add-opens "java.base/java.$p=ALL-UNNAMED")
done
exec java "${opens[@]}" -jar "$jar" "$@"
