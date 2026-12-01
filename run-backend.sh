#!/usr/bin/env bash
# Khởi động Backend (cổng 8080). Tham số thêm được chuyển cho Spring, ví dụ: --spring.profiles.active=postgres
set -euo pipefail
cd "$(dirname "$0")"
jar=backend/target/backend-1.0.0-SNAPSHOT.jar
[ -f "$jar" ] || mvn -q -B install -DskipTests -pl backend -am
exec java -jar "$jar" "$@"
