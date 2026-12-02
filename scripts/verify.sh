#!/usr/bin/env bash
# Cổng kiểm tra: build + toàn bộ test. --final: thêm E2E và yêu cầu docs/TASKS.md không còn việc mở.
set -uo pipefail
cd "$(dirname "$0")/.."
fail=0
# Lớp do IDE biên dịch có thể mới hơn mã nguồn và làm Maven bỏ qua biên dịch lại: luôn build sạch.
rm -rf */target/classes */target/test-classes
echo "== build + test =="
log="$(mktemp)"
if ! mvn -B install > "$log" 2>&1; then
  fail=1
  grep -E "ERROR|FAIL" "$log" | head -40
fi
grep -E "Tests run:.*Time" "$log" | sed 's/^\[[A-Z]*\] //'
rm -f "$log"
if [ "${1:-}" = "--final" ]; then
  echo "== e2e =="
  if [ -x scripts/e2e.sh ]; then scripts/e2e.sh || fail=1; else echo "thiếu scripts/e2e.sh"; fail=1; fi
  echo "== việc còn mở =="
  if grep -nE '^- \[ \]' docs/TASKS.md; then fail=1; else echo "không còn"; fi
fi
[ $fail -eq 0 ] && echo "VERIFY: PASS" || echo "VERIFY: FAIL"
exit $fail
