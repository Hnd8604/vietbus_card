#!/usr/bin/env bash
# Tạo dữ liệu demo: 1 tuần đi lại của 13 thẻ, chạy qua đúng luồng thật (Backend + dịch vụ desktop + thẻ JCardSim),
# nên mọi giao dịch đều có chữ ký thẻ và đối soát phải ra 0 bất thường.
#
# Dữ liệu hiện có trong data/ và cards/ được chuyển sang backups/<thời điểm>/ rồi seed lại từ đầu.
# Backend phải đang TẮT (H2 khóa file); script tự bật Backend tạm để seed rồi tắt.
#
# Dùng: scripts/seed-demo.sh              seed vào data/ và cards/ của repo
#       scripts/seed-demo.sh --skip-build dùng jar đã build sẵn
#       SEED_DIR=/tmp/x PORT=18080 scripts/seed-demo.sh   seed vào thư mục khác (thử nghiệm)
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
base="${SEED_DIR:-$root}"
port="${PORT:-8080}"
url="http://127.0.0.1:$port"
skip_build=0
for arg in "$@"; do
  case "$arg" in
    --skip-build) skip_build=1 ;;
    -h|--help) sed -n '2,10p' "$0"; exit 0 ;;
    *) echo "Tham số không hợp lệ: $arg (xem --help)"; exit 2 ;;
  esac
done

backend_jar="$root/backend/target/backend-1.0.0-SNAPSHOT.jar"
desktop_jar="$root/desktop/target/vietbus-desktop.jar"
backend_pid=""
work="$(mktemp -d "${TMPDIR:-/tmp}/vietbus-seed.XXXXXX")"

cleanup() {
  if [ -n "$backend_pid" ] && kill -0 "$backend_pid" 2>/dev/null; then
    echo "== Tắt Backend tạm =="
    kill "$backend_pid" 2>/dev/null || true
    for _ in $(seq 1 30); do kill -0 "$backend_pid" 2>/dev/null || break; sleep 0.5; done
    kill -9 "$backend_pid" 2>/dev/null || true
  fi
  rm -rf "$work"
}
trap cleanup EXIT
trap 'exit 130' INT TERM

healthy() { curl -fsS "$url/api/health" 2>/dev/null | grep -q '"UP"'; }

if healthy; then
  echo "Backend đang chạy ở $url. Hãy tắt Backend (và Desktop) trước khi seed, vì seed sẽ làm mới data/."
  exit 1
fi

if [ "$skip_build" = 0 ] || [ ! -f "$backend_jar" ] || [ ! -f "$desktop_jar" ]; then
  echo "== Build common, card-applet, backend, desktop =="
  (cd "$root" && mvn -q -B install -DskipTests -pl common,card-applet,backend,desktop -am)
fi

mkdir -p "$base"
if [ -e "$base/data" ] || [ -e "$base/cards" ]; then
  backup="$base/backups/$(date +%Y%m%d-%H%M%S)"
  mkdir -p "$backup"
  for d in data cards; do
    if [ -e "$base/$d" ]; then mv "$base/$d" "$backup/"; fi
  done
  echo "== Đã chuyển dữ liệu cũ sang $backup =="
fi
mkdir -p "$base/data" "$base/cards"

echo "== Khởi động Backend tạm ở $url =="
(cd "$base" && exec java -jar "$backend_jar" --server.address=127.0.0.1 --server.port="$port") \
  > "$base/data/seed-backend.log" 2>&1 &
backend_pid=$!
for _ in $(seq 1 120); do
  healthy && break
  if ! kill -0 "$backend_pid" 2>/dev/null; then
    tail -40 "$base/data/seed-backend.log"
    echo "Backend dừng khi khởi động"
    exit 1
  fi
  sleep 1
done
healthy || { tail -40 "$base/data/seed-backend.log"; echo "Backend không sẵn sàng"; exit 1; }

opens=()
for p in security math util util.concurrent.atomic lang nio; do
  opens+=(--add-opens "java.base/java.$p=ALL-UNNAMED")
done
java "${opens[@]}" -Djava.awt.headless=true -cp "$desktop_jar" com.buscard.desktop.demo.DemoSeeder \
  "$url" "$base/cards" "$work" 2>&1 | grep --line-buffered -v '^getInstance of assymetric algo'
echo "== Seed xong. Chạy hệ thống: ./run-all.sh --skip-build =="
