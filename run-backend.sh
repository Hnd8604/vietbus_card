#!/usr/bin/env bash
# Khởi động Backend (cổng 8080). Tham số thêm được chuyển cho Spring, ví dụ: --server.port=9090
# CSDL: bật PostgreSQL bằng docker compose, trừ khi đã đặt BUSCARD_DB_URL trỏ tới một PostgreSQL có sẵn.
set -euo pipefail
cd "$(dirname "$0")"
[ -n "${BUSCARD_DB_URL:-}" ] || scripts/db.sh up
jar=backend/target/backend-1.0.0-SNAPSHOT.jar
[ -f "$jar" ] || mvn -q -B install -DskipTests -pl backend -am
exec java -jar "$jar" "$@"
