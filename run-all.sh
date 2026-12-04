#!/usr/bin/env bash
# Chạy toàn bộ hệ thống bằng một lệnh: cài jcardsim (nếu thiếu) → build → Backend (nền) → Desktop.
# Đóng Desktop hoặc Ctrl+C thì Backend cũng tắt.
#
# Dùng: ./run-all.sh               build lại rồi chạy (H2, cổng 8080)
#       ./run-all.sh --skip-build  dùng jar đã build sẵn
#       ./run-all.sh --postgres    dùng PostgreSQL qua docker compose thay H2
#       ./run-all.sh --seed        làm mới data/ và cards/ bằng dữ liệu demo (scripts/seed-demo.sh) rồi chạy
#       PORT=9090 ./run-all.sh     đổi cổng Backend
set -euo pipefail
cd "$(dirname "$0")"

port="${PORT:-8080}"
url="http://localhost:$port"
skip_build=0
postgres=0
seed=0
for arg in "$@"; do
  case "$arg" in
    --skip-build) skip_build=1 ;;
    --postgres) postgres=1 ;;
    --seed) seed=1 ;;
    -h|--help) sed -n '2,10p' "$0"; exit 0 ;;
    *) echo "Tham số không hợp lệ: $arg (xem --help)"; exit 2 ;;
  esac
done

backend_jar=backend/target/backend-1.0.0-SNAPSHOT.jar
desktop_jar=desktop/target/vietbus-desktop.jar
log_dir=data
backend_log="$log_dir/backend.log"
backend_pid=""

cleanup() {
  if [ -n "$backend_pid" ] && kill -0 "$backend_pid" 2>/dev/null; then
    echo "== Tắt Backend =="
    kill "$backend_pid" 2>/dev/null || true
    for _ in $(seq 1 30); do kill -0 "$backend_pid" 2>/dev/null || break; sleep 0.5; done
    kill -9 "$backend_pid" 2>/dev/null || true
  fi
}
trap cleanup EXIT
trap 'exit 130' INT TERM

healthy() { curl -fsS "$url/api/health" 2>/dev/null | grep -q '"UP"'; }

if [ ! -d "$HOME/.m2/repository/com/licel/jcardsim/3.0.5-vietbus" ]; then
  echo "== Cài jcardsim đã vá (một lần, cần mạng) =="
  scripts/setup-jcardsim.sh
fi

if [ "$skip_build" = 0 ] || [ ! -f "$backend_jar" ] || [ ! -f "$desktop_jar" ]; then
  echo "== Build common, card-applet, backend, desktop =="
  mvn -q -B install -DskipTests -pl common,card-applet,backend,desktop -am
fi

if [ "$seed" = 1 ]; then
  if [ "$postgres" = 1 ]; then
    echo "--seed chỉ dùng với H2 (data/), không dùng cùng --postgres"; exit 2
  fi
  PORT="$port" scripts/seed-demo.sh --skip-build
fi

spring_args=(--server.port="$port")
if [ "$postgres" = 1 ]; then
  echo "== Khởi động PostgreSQL (docker compose) =="
  docker compose up -d
  spring_args+=(--spring.profiles.active=postgres)
fi

if healthy; then
  echo "== Backend đã chạy sẵn ở $url, dùng luôn =="
else
  mkdir -p "$log_dir"
  echo "== Khởi động Backend ở $url (log: $backend_log) =="
  java -jar "$backend_jar" "${spring_args[@]}" > "$backend_log" 2>&1 &
  backend_pid=$!
  for _ in $(seq 1 120); do
    healthy && break
    if ! kill -0 "$backend_pid" 2>/dev/null; then
      tail -40 "$backend_log"
      echo "Backend dừng khi khởi động, xem $backend_log"
      exit 1
    fi
    sleep 1
  done
  if ! healthy; then
    tail -40 "$backend_log"
    echo "Backend không sẵn sàng sau 120 giây, xem $backend_log"
    exit 1
  fi
fi

echo "== Mở Desktop (đăng nhập admin / kiosk / terminal) =="
opens=()
for p in security math util util.concurrent.atomic lang nio; do
  opens+=(--add-opens "java.base/java.$p=ALL-UNNAMED")
done
BACKEND_URL="$url" java "${opens[@]}" -jar "$desktop_jar"
