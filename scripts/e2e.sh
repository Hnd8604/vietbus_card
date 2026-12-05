#!/usr/bin/env bash
# Kiểm thử đầu-cuối: Backend thật (database PostgreSQL tạm, khóa chủ tạm, cổng trống) + dịch vụ desktop + thẻ JCardSim.
# Cần Docker: database tạm được tạo trong Postgres của docker compose và luôn bị xóa khi kết thúc.
# Dùng: scripts/e2e.sh            (build common, card-applet, backend, desktop rồi chạy)
#       E2E_SKIP_BUILD=1 scripts/e2e.sh   (dùng các artifact đã build sẵn)
set -uo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
cd "$root"

work="$(mktemp -d "${TMPDIR:-/tmp}/vietbus-e2e.XXXXXX")"
backend_pid=""
# shellcheck source=db.sh
. "$root/scripts/db.sh"
e2e_db="buscard_e2e_$(date +%s)_$$"
db_created=0

cleanup() {
  if [ -n "$backend_pid" ] && kill -0 "$backend_pid" 2>/dev/null; then
    kill "$backend_pid" 2>/dev/null
    for _ in $(seq 1 30); do kill -0 "$backend_pid" 2>/dev/null || break; sleep 0.5; done
    kill -9 "$backend_pid" 2>/dev/null || true
    wait "$backend_pid" 2>/dev/null || true
  fi
  if [ $db_created -eq 1 ]; then db_drop "$e2e_db" > /dev/null 2>&1 || echo "Không xóa được database tạm $e2e_db"; fi
  rm -rf "$work"
}
trap cleanup EXIT
trap 'exit 130' INT TERM

mvn_flags=(-B)
if [ -z "${E2E_ONLINE:-}" ]; then mvn_flags+=(-o); fi

if [ "${E2E_SKIP_BUILD:-}" != "1" ]; then
  echo "== e2e: build =="
  if ! mvn "${mvn_flags[@]}" -q install -DskipTests -pl common,card-applet,backend,desktop > "$work/build.log" 2>&1; then
    tail -40 "$work/build.log"
    echo "E2E: FAIL (build)"
    exit 1
  fi
fi

jar="$root/backend/target/backend-1.0.0-SNAPSHOT.jar"
if [ ! -f "$jar" ]; then
  echo "thiếu $jar"
  echo "E2E: FAIL"
  exit 1
fi

echo "== e2e: PostgreSQL (database tạm $e2e_db) =="
if ! db_up || ! db_create "$e2e_db"; then
  echo "E2E: FAIL (không có PostgreSQL)"
  exit 1
fi
db_created=1

port="$(python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1", 0)); print(s.getsockname()[1]); s.close()')"
url="http://127.0.0.1:$port"
mkdir -p "$work/backend"

echo "== e2e: backend $url (dữ liệu tạm $work) =="
# Chạy từ thư mục tạm để mọi đường dẫn tương đối (./data) cũng nằm ở đó; không gì đụng đến data/ của repo.
(
  cd "$work/backend" || exit 1
  export BUSCARD_MASTER_KEY
  BUSCARD_MASTER_KEY="$(head -c 32 /dev/urandom | base64 | tr -d '\n')"
  export BUSCARD_ADMIN_PASSWORD=admin123 BUSCARD_KIOSK_PASSWORD=kiosk123 BUSCARD_TERMINAL_PASSWORD=terminal123
  exec java -jar "$jar" \
    --server.address=127.0.0.1 \
    --server.port="$port" \
    "--spring.datasource.url=jdbc:postgresql://127.0.0.1:5432/$e2e_db" \
    --buscard.master-key-file="$work/backend/data/master.key"
) > "$work/backend.log" 2>&1 &
backend_pid=$!

ready=0
for _ in $(seq 1 120); do
  if ! kill -0 "$backend_pid" 2>/dev/null; then break; fi
  if curl -sf "$url/api/health" 2>/dev/null | grep -q '"UP"'; then ready=1; break; fi
  sleep 0.5
done
if [ $ready -ne 1 ]; then
  echo "Backend không khởi động được:"
  tail -40 "$work/backend.log"
  echo "E2E: FAIL"
  exit 1
fi

echo "== e2e: kịch bản =="
status=0
mvn "${mvn_flags[@]}" -pl e2e test -Dbackend.url="$url" -Djava.io.tmpdir="$work" > "$work/test.log" 2>&1 || status=$?
grep -E "Tests run:|FAIL|ERROR\]|expected:|AssertionFailed|refused:|accepted:" "$work/test.log" | grep -v -e "systemPath" -e "^\[INFO\] *$" | head -80
if [ $status -ne 0 ]; then
  echo "-- backend log (cuối) --"
  grep -E "ERROR|Exception" "$work/backend.log" | tail -15
  echo "E2E: FAIL"
  exit 1
fi
echo "E2E: PASS"
