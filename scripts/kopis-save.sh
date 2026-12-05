#!/bin/bash
# KOPIS 공연 목록·상세·공연장 상세 응답을 파일로 저장한다. 저장한 디렉터리는 event가
# KOPIS_FIXTURE_DIR로 읽는다(키 없이 실행하는 fixture 모드).
#
# 사용법:
#   KOPIS_API_KEY=... scripts/kopis-save.sh <저장 디렉터리> [시작일 YYYYMMDD] [종료일 YYYYMMDD]
# 환경 변수:
#   MAX_LIST_PAGES  목록 최대 페이지 수(기본 2). 페이지당 ROWS건(기본 100)
#   MAX_CALLS       이번 실행의 최대 호출 수(기본 50). 하루 100회 한도이고 이 스크립트는 event의 호출 장부를 거치지 않으므로,
#                  같은 날 live 모드 동기화와 합쳐 100회 안이어야 한다
#   BASE_URL        기본 http://www.kopis.or.kr/openApi/restful
#
# GNU date가 필요하다(종료일 기본값 계산).
# 이미 저장한 상세·공연장 파일은 다시 받지 않는다. 한도에 걸리면 같은 명령을 다음 날 다시 실행하면 이어서 받는다.
# 목록은 매번 새로 받으므로 호출 수에 들어간다. 응답을 서비스에 쓰기 전에 KOPIS 이용 약관과 출처 표기 의무를 확인한다.
set -euo pipefail

OUT="${1:?저장 디렉터리}"
FROM="${2:-$(date +%Y%m%d)}"
TO="${3:-$(date -d "+90 days" +%Y%m%d)}"
BASE_URL="${BASE_URL:-http://www.kopis.or.kr/openApi/restful}"
ROWS="${ROWS:-100}"
MAX_LIST_PAGES="${MAX_LIST_PAGES:-2}"
MAX_CALLS="${MAX_CALLS:-50}"
: "${KOPIS_API_KEY:?KOPIS_API_KEY가 필요하다}"

mkdir -p "$OUT"
calls=0

# 호출 수 상한 안에서 URL을 받아 파일에 쓴다. 상한을 넘으면 1을 돌려준다
fetch() {
    local url="$1" dest="$2"
    if [ "$calls" -ge "$MAX_CALLS" ]; then
        return 1
    fi
    calls=$((calls + 1))
    curl -fsS --max-time 20 "$url" -o "$dest.tmp"
    mv "$dest.tmp" "$dest"
}

# 1) 목록: 페이지를 받아 <db> 항목을 하나의 파일로 합친다(fixture 모드는 목록 파일 하나를 첫 페이지로 돌려준다)
body=""
for page in $(seq 1 "$MAX_LIST_PAGES"); do
    tmp="$OUT/.list-$page.xml"
    fetch "$BASE_URL/pblprfr?service=$KOPIS_API_KEY&stdate=$FROM&eddate=$TO&cpage=$page&rows=$ROWS" "$tmp" || break
    items=$(tr -d '\n' < "$tmp" | grep -o '<db>.*</db>' | sed 's/^<db>/<db>/' || true)
    rm -f "$tmp"
    [ -z "$items" ] && break
    body="$body$items"
    count=$(printf '%s' "$items" | grep -o '<db>' | wc -l)
    [ "$count" -lt "$ROWS" ] && break
done
if [ -z "$body" ]; then
    echo "목록이 비어 있다. 저장하지 않는다." >&2
    exit 1
fi
printf '<?xml version="1.0" encoding="UTF-8" standalone="yes"?><dbs>%s</dbs>\n' "$body" > "$OUT/pblprfr-list.xml"
total=$(grep -o '<mt20id>[^<]*</mt20id>' "$OUT/pblprfr-list.xml" | wc -l)
echo "목록 $total건 저장 (호출 $calls회)"

# 2) 상세와 공연장 상세. 이미 있는 파일은 건너뛴다
saved=0
for id in $(grep -o '<mt20id>[^<]*</mt20id>' "$OUT/pblprfr-list.xml" | sed 's/<[^>]*>//g'); do
    file="$OUT/pblprfr-$id.xml"
    if [ ! -s "$file" ]; then
        fetch "$BASE_URL/pblprfr/$id?service=$KOPIS_API_KEY" "$file" || { echo "호출 상한($MAX_CALLS)에 도달했다. 다음에 이어서 받는다."; break; }
        saved=$((saved + 1))
    fi
    fac=$(grep -o '<mt10id>[^<]*</mt10id>' "$file" | head -1 | sed 's/<[^>]*>//g' || true)
    if [ -n "$fac" ] && [ ! -s "$OUT/prfplc-$fac.xml" ]; then
        fetch "$BASE_URL/prfplc/$fac?service=$KOPIS_API_KEY" "$OUT/prfplc-$fac.xml" || { echo "호출 상한($MAX_CALLS)에 도달했다. 다음에 이어서 받는다."; break; }
    fi
done
echo "새로 받은 상세 $saved건, 이번 실행 호출 $calls회, 저장 위치 $OUT"
