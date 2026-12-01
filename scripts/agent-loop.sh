#!/usr/bin/env bash
# Chạy agent không cần người trông cho đến khi `verify.sh --final` pass hoặc hết số vòng (mặc định 10).
# Quyền giới hạn theo danh sách bên dưới; không push, không bỏ qua kiểm tra quyền.
set -uo pipefail
cd "$(dirname "$0")/.."
max="${1:-10}"
branch="$(git branch --show-current)"
[ "$branch" = "main" ] && { echo "Không chạy trên main."; exit 2; }
for i in $(seq 1 "$max"); do
  echo "=== vòng $i/$max ==="
  if scripts/verify.sh --final; then echo "HOÀN THÀNH"; exit 0; fi
  claude -p "/hoan-thanh" --permission-mode acceptEdits \
    --allowedTools "Read,Edit,Write,Agent,Bash(mvn:*),Bash(scripts/verify.sh:*),Bash(scripts/e2e.sh:*),Bash(git status:*),Bash(git diff:*),Bash(git add:*),Bash(git commit:*),Bash(grep:*),Bash(ls:*)" \
    --disallowedTools "Bash(git push:*)" || { echo "vòng $i lỗi (có thể hết hạn mức), chờ ${RETRY_WAIT:-1800}s rồi thử lại"; sleep "${RETRY_WAIT:-1800}"; }
done
scripts/verify.sh --final && { echo "HOÀN THÀNH"; exit 0; }
echo "Hết $max vòng mà chưa xong, xem docs/TASKS.md"; exit 1
