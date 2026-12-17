#!/bin/bash
# k6 요약(k6.txt)의 점유 결과를 판정한다. 성공이 없거나 오류(409가 아닌 실패)가 있거나 결과 줄이 없으면 exit 1.
# 사용법: perf/open-sale/check-holds.sh <k6.txt>
set -euo pipefail
LINE="$(grep -E '^hold_ok=[0-9]+ .* error=[0-9]+' "${1:?k6.txt 경로}" || true)"
OK="$(sed -n 's/^hold_ok=\([0-9]*\) .*/\1/p' <<< "$LINE")"
ERROR="$(sed -n 's/.* error=\([0-9]*\).*/\1/p' <<< "$LINE")"
if [ -z "$LINE" ] || [ "$OK" = "0" ] || [ "$ERROR" != "0" ]; then
    echo "점유 판정 실패: ${LINE:-k6 요약에 점유 결과가 없다}" >&2
    exit 1
fi
echo "점유 판정 통과: hold_ok=$OK error=$ERROR"
