#!/usr/bin/env bash
# Chạy toàn bộ hệ thống bằng một lệnh: cài jcardsim (nếu thiếu) → build → PostgreSQL → Backend (nền) → Desktop.
# Đóng Desktop hoặc Ctrl+C thì Backend và PostgreSQL cũng tắt (dữ liệu vẫn giữ trong volume Docker).
# CSDL: PostgreSQL qua docker compose (scripts/db.sh); đặt BUSCARD_DB_URL để dùng một PostgreSQL có sẵn.
#
# Dùng: ./run-all.sh                  build lại rồi chạy tất cả (cổng 8080)
#       ./run-all.sh --skip-build     dùng jar đã build sẵn
#       ./run-all.sh --seed           làm mới CSDL và cards/ bằng dữ liệu demo (scripts/seed-demo.sh) rồi chạy
#       ./run-all.sh --keep-db        khi thoát vẫn để PostgreSQL chạy (lần sau khởi động nhanh hơn)
#       ./run-all.sh --backend-only   chỉ PostgreSQL + Backend, Ctrl+C để tắt (kịch bản cần tắt riêng Backend)
#       ./run-all.sh --desktop-only   chỉ mở Desktop, nối tới Backend ở BACKEND_URL (mặc định cổng PORT)
#       ./run-all.sh --stop           tắt mọi Desktop, Backend VietBus và PostgreSQL đang chạy (từ terminal khác)
#       PORT=9090 ./run-all.sh        đổi cổng Backend
set -euo pipefail
cd "$(dirname "$0")"

port="${PORT:-8080}"
url="http://localhost:$port"
skip_build=0
seed=0
keep_db=0
stop=0
mode=all
for arg in "$@"; do
  case "$arg" in
    --skip-build) skip_build=1 ;;
    --seed) seed=1 ;;
    --keep-db) keep_db=1 ;;
    --stop) stop=1 ;;
    --backend-only) mode=backend ;;
    --desktop-only) mode=desktop ;;
    -h|--help) sed -n '2,14p' "$0"; exit 0 ;;
    *) echo "Tham số không hợp lệ: $arg (xem --help)"; exit 2 ;;
  esac
done
if [ "$mode" = desktop ] && [ "$seed" = 1 ]; then
  echo "--seed cần bật Backend, không dùng cùng --desktop-only"; exit 2
fi

backend_jar=backend/target/backend-1.0.0-SNAPSHOT.jar
desktop_jar=desktop/target/vietbus-desktop.jar
log_dir=data
# Mỗi cổng một tệp log, để hai Backend chạy song song không ghi đè log của nhau.
if [ "$port" = 8080 ]; then backend_log="$log_dir/backend.log"; else backend_log="$log_dir/backend-$port.log"; fi
backend_pid=""
db_started=0      # 1 khi script này bật PostgreSQL của docker compose
backend_reused=0  # 1 khi dùng lại một Backend đã chạy sẵn: khi đó không tắt CSDL mà Backend đó đang dùng

# stop_pids <pid...>: gửi SIGTERM, chờ tối đa 15 giây rồi mới buộc dừng.
stop_pids() {
  [ $# -gt 0 ] || return 0
  kill "$@" 2>/dev/null || true
  for _ in $(seq 1 30); do
    local alive=0
    for p in "$@"; do kill -0 "$p" 2>/dev/null && alive=1; done
    [ $alive = 1 ] || return 0
    sleep 0.5
  done
  kill -9 "$@" 2>/dev/null || true
}

stop_db() {
  if [ -z "${BUSCARD_DB_URL:-}" ] && command -v docker > /dev/null; then
    echo "== Tắt PostgreSQL (dữ liệu vẫn giữ trong volume) =="
    scripts/db.sh down > /dev/null 2>&1 || echo "Không tắt được PostgreSQL: chạy scripts/db.sh down"
  fi
}

cleanup() {
  if [ -n "$backend_pid" ] && kill -0 "$backend_pid" 2>/dev/null; then
    echo "== Tắt Backend =="
    stop_pids "$backend_pid"
  fi
  if [ $db_started = 1 ] && [ $keep_db = 0 ] && [ $backend_reused = 0 ]; then stop_db; fi
}

if [ "$stop" = 1 ]; then
  mapfile -t desktop_pids < <(pgrep -f "vietbus-desktop\\.jar" || true)
  mapfile -t backend_pids < <(pgrep -f "backend-1\\.0\\.0-SNAPSHOT\\.jar" || true)
  if [ ${#desktop_pids[@]} -gt 0 ]; then echo "== Tắt Desktop (${desktop_pids[*]}) =="; stop_pids "${desktop_pids[@]}"; fi
  if [ ${#backend_pids[@]} -gt 0 ]; then echo "== Tắt Backend (${backend_pids[*]}) =="; stop_pids "${backend_pids[@]}"; fi
  stop_db
  echo "Đã dừng tất cả."
  exit 0
fi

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

if [ "$mode" != desktop ]; then
  if [ "$seed" = 1 ]; then
    PORT="$port" scripts/seed-demo.sh --skip-build
  fi

  if [ -z "${BUSCARD_DB_URL:-}" ]; then
    echo "== Khởi động PostgreSQL (docker compose) =="
    scripts/db.sh up
    db_started=1
  fi

  if healthy; then
    echo "== Backend đã chạy sẵn ở $url, dùng luôn (khi thoát sẽ không tắt Backend đó và PostgreSQL) =="
    backend_reused=1
  else
    mkdir -p "$log_dir"
    echo "== Khởi động Backend ở $url (log: $backend_log) =="
    java -jar "$backend_jar" --server.port="$port" > "$backend_log" 2>&1 &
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
fi

if [ "$mode" = backend ]; then
  if [ $backend_reused = 1 ]; then exit 0; fi
  echo "== Backend sẵn sàng ở $url. Ctrl+C để tắt Backend và PostgreSQL =="
  # Hiện log trong terminal; tail tự dừng khi Backend dừng.
  tail -n 0 --pid="$backend_pid" -f "$backend_log" || true
  wait "$backend_pid" 2>/dev/null || true
  exit 0
fi

echo "== Mở Desktop (đăng nhập admin / kiosk / terminal) =="
opens=()
for p in security math util util.concurrent.atomic lang nio; do
  opens+=(--add-opens "java.base/java.$p=ALL-UNNAMED")
done
# Chạy tất cả thì Desktop luôn nối tới Backend vừa bật; --desktop-only thì cho đổi bằng BACKEND_URL.
desktop_url="$url"
if [ "$mode" = desktop ]; then desktop_url="${BACKEND_URL:-$url}"; fi
BACKEND_URL="$desktop_url" java "${opens[@]}" -jar "$desktop_jar"
