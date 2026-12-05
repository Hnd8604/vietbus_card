#!/usr/bin/env bash
# Quản lý CSDL PostgreSQL cục bộ (docker compose, dịch vụ "postgres" trong docker-compose.yml).
#
# Dùng: scripts/db.sh up               bật Postgres và chờ sẵn sàng
#       scripts/db.sh psql [db]        mở psql (mặc định database buscard), xem được cả khi Backend đang chạy
#       scripts/db.sh backup [db] [dir] ghi bản sao lưu SQL vào dir (mặc định backups/<thời điểm>/)
#       scripts/db.sh reset [db]       sao lưu rồi xóa và tạo lại database trống (Backend phải đang tắt)
#       scripts/db.sh create <db>      tạo database trống nếu chưa có
#       scripts/db.sh drop <db>        xóa database (ngắt mọi kết nối đang mở)
#       scripts/db.sh down             tắt Postgres (dữ liệu vẫn giữ trong volume buscard-pgdata)
#
# Script khác có thể "source" tệp này để dùng các hàm db_up, db_psql, db_backup, db_create, db_drop.

db_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
db_user="${BUSCARD_DB_USER:-buscard}"
db_default="buscard"

# docker compose exec mặc định đọc stdin: các lệnh phụ đọc từ /dev/null để không nuốt mất dữ liệu của lệnh gọi
# (ví dụ tệp SQL trong "scripts/db.sh psql < x.sql"). Chỉ db_compose_stdin và db_psql được đọc stdin thật.
db_compose() { (cd "$db_root" && docker compose "$@") < /dev/null; }
db_compose_stdin() { (cd "$db_root" && docker compose "$@"); }

# Chỉ chấp nhận tên database dạng định danh đơn giản, để ghép vào câu SQL an toàn.
db_check_name() {
  if [[ ! "$1" =~ ^[a-z_][a-z0-9_]*$ ]]; then
    echo "Tên database không hợp lệ: $1 (chỉ chữ thường, số, dấu gạch dưới)" >&2
    return 2
  fi
}

db_up() {
  if ! command -v docker > /dev/null; then
    echo "Không tìm thấy docker. Cài Docker hoặc đặt BUSCARD_DB_URL trỏ tới một PostgreSQL có sẵn." >&2
    return 1
  fi
  local out
  if ! out="$(db_compose up -d --quiet-pull postgres 2>&1)"; then
    echo "$out" >&2
    return 1
  fi
  # Hỏi qua TCP: lần chạy đầu, image khởi tạo CSDL bằng một server tạm chỉ nghe socket nội bộ rồi khởi động lại,
  # nên hỏi qua socket sẽ báo sẵn sàng quá sớm.
  for _ in $(seq 1 60); do
    if db_compose exec -T postgres pg_isready -q -h 127.0.0.1 -U "$db_user" -d postgres 2> /dev/null; then return 0; fi
    sleep 1
  done
  echo "PostgreSQL không sẵn sàng sau 60 giây (docker compose logs postgres)" >&2
  return 1
}

# db_psql <db> [tham số psql...]: chạy psql bên trong container.
db_psql() {
  local db="$1"; shift
  db_compose_stdin exec -T postgres psql -v ON_ERROR_STOP=1 -q -U "$db_user" -d "$db" "$@"
}

db_exists() {
  db_check_name "$1" || return 2
  [ "$(db_psql postgres -tAc "SELECT 1 FROM pg_database WHERE datname = '$1'" < /dev/null)" = "1" ]
}

db_create() {
  db_check_name "$1" || return 2
  db_exists "$1" || db_psql postgres -c "CREATE DATABASE $1 OWNER $db_user" < /dev/null
}

db_drop() {
  db_check_name "$1" || return 2
  db_psql postgres -c "DROP DATABASE IF EXISTS $1 WITH (FORCE)" < /dev/null
}

# db_backup <db> <dir>: ghi <dir>/<db>.sql nếu database tồn tại.
db_backup() {
  local db="$1" dir="$2"
  db_check_name "$db" || return 2
  db_exists "$db" || return 0
  mkdir -p "$dir"
  db_compose exec -T postgres pg_dump -U "$db_user" --no-owner "$db" > "$dir/$db.sql"
  echo "== Đã sao lưu database $db vào $dir/$db.sql =="
}

if [ "${BASH_SOURCE[0]}" = "$0" ]; then
  set -euo pipefail
  cmd="${1:-}"
  db="${2:-$db_default}"
  case "$cmd" in
    up) db_up; echo "PostgreSQL sẵn sàng ở localhost:5432" ;;
    psql)
      db_up; db_check_name "$db"
      # Đọc từ tệp (scripts/db.sh psql < x.sql) thì không cấp TTY và dừng ở lỗi đầu tiên.
      if [ -t 0 ]; then db_compose_stdin exec postgres psql -U "$db_user" -d "$db"
      else db_psql "$db"; fi
      ;;
    backup) db_up; db_backup "$db" "${3:-$db_root/backups/$(date +%Y%m%d-%H%M%S)}" ;;
    reset)
      db_up
      db_backup "$db" "$db_root/backups/$(date +%Y%m%d-%H%M%S)"
      db_drop "$db"; db_create "$db"
      echo "== Database $db đã trống =="
      ;;
    create) [ $# -ge 2 ] || { echo "Thiếu tên database"; exit 2; }; db_up; db_create "$db" ;;
    drop) [ $# -ge 2 ] || { echo "Thiếu tên database"; exit 2; }; db_up; db_drop "$db" ;;
    down) db_compose stop postgres ;;
    *) sed -n '2,12p' "$0"; exit 2 ;;
  esac
fi
