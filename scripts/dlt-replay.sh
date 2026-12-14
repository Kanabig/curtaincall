#!/bin/bash
# DLT의 메시지를 원래 토픽으로 다시 넣는다. 서비스의 /actuator/dlt 재투입을 부르며, 원래 키·값·헤더를 그대로 보내고
# DLT 기록용 헤더(kafka_dlt-*)만 뗀다. DLT의 메시지는 지우지 않는다. 같은 메시지를 다시 넣어도 소비 측 processed_event가
# 두 번째를 건너뛰므로 이중 처리되지 않는다.
# queue는 /actuator/dlt가 없어 kafka 컨테이너의 콘솔 도구로 키·값만 다시 넣는다(헤더 X-Request-Id는 빠진다).
# queue의 반영은 Redis에서 멱등이고, 삭제된 회차에 온 닫기·매진 이벤트는 무시된다.
#
# 사용법: scripts/dlt-replay.sh [-p compose 프로젝트] [-f compose 파일] [-n 최대 건수] [-o 파티션:오프셋,...] [-y] <서비스> <DLT 토픽>
#   -n  앞에서부터 이 건수까지만 넣는다(기본 10). -o를 주면 -n은 무시한다
#   -o  지정한 메시지만 넣는다. dlt-inspect.sh의 '위치' 열 값
#   -y  대상 확인 질문 없이 실행한다
# 실행 전에 대상 메시지를 목록으로 보여 주고 확인을 받는다.
set -euo pipefail

PROJECT="" FILE="compose.yml" LIMIT=10 OFFSETS="" YES=0
while getopts "p:f:n:o:y" opt; do
    case "$opt" in
        p) PROJECT="$OPTARG" ;;
        f) FILE="$OPTARG" ;;
        n) LIMIT="$OPTARG" ;;
        o) OFFSETS="$OPTARG" ;;
        y) YES=1 ;;
        *) sed -n 2,14p "$0"; exit 2 ;;
    esac
done
shift $((OPTIND - 1))
[ "$#" -eq 2 ] || { sed -n 2,14p "$0"; exit 2; }
svc="$1" topic="$2"
case "$svc" in event) port=8082 ;; reservation) port=8084 ;; payment) port=8085 ;; queue) port="" ;; *) echo "지원하지 않는 서비스: $svc" >&2; exit 2 ;; esac
compose() { docker compose ${PROJECT:+-p "$PROJECT"} -f "$FILE" "$@"; }

confirm() {
    [ "$YES" = 1 ] && return
    read -r -p "원인을 해소했고 위 메시지를 다시 넣는다. 계속할까요? [y/N] " answer
    [ "$answer" = y ] || { echo "취소"; exit 1; }
}

if [ "$svc" = queue ]; then
    . "$(dirname "$0")/dlt-kafka-lib.sh"
    case " $QUEUE_DLT_TOPICS " in *" $topic "*) ;; *) echo "queue의 DLT가 아니다: $topic ($QUEUE_DLT_TOPICS)" >&2; exit 2 ;; esac
    entries=$(kafka_read "$topic") || exit 1
    if [ -n "$OFFSETS" ]; then
        selected=$(awk -F "$SEP" -v o=",$OFFSETS," 'index(o, "," $1 ":" $2 ",")' <<< "$entries")
    else
        selected=$(head -n "$LIMIT" <<< "$entries")
    fi
    [ -n "$selected" ] || { echo "대상 메시지가 없다: $svc $topic"; exit 1; }
    echo "다시 넣을 메시지 $(wc -l <<< "$selected")건 ($svc, $topic)"
    kafka_table <<< "$selected"
    confirm
    # DLT 이름은 {원래 토픽}.queue.DLT다
    original="${topic%.queue.DLT}"
    messages=$(awk -F "$SEP" -v OFS="$SEP" '$4 != "" { print $3, $4 }' <<< "$selected")
    [ -n "$messages" ] || { echo "다시 넣을 수 있는 메시지가 없다" >&2; exit 1; }
    # 콘솔 프로듀서는 발행에 실패해도 0으로 끝날 수 있어 출력의 ERROR를 본다
    out=$(compose exec -T kafka $KAFKA_BIN/kafka-console-producer.sh --bootstrap-server localhost:9092 --topic "$original" \
        --reader-property parse.key=true --reader-property key.separator="$SEP" <<< "$messages" 2>&1) || { echo "$out" >&2; exit 1; }
    if grep -q ERROR <<< "$out"; then echo "$out" >&2; exit 1; fi
    echo "$(wc -l <<< "$messages")건을 $original 에 다시 넣었다"
    exit 0
fi
base="http://localhost:$port/actuator/dlt/$topic"

entries=$(compose exec -T "$svc" curl -fsS "$base?limit=1000")
if [ -n "$OFFSETS" ]; then
    selected=$(echo "$entries" | jq -c --arg o ",$OFFSETS," '[.[] | select("\(.partition):\(.offset)" as $id | $o | contains(",\($id),"))]')
else
    selected=$(echo "$entries" | jq -c --argjson n "$LIMIT" '.[0:$n]')
fi
count=$(echo "$selected" | jq 'length')
[ "$count" -gt 0 ] || { echo "대상 메시지가 없다: $svc $topic"; exit 1; }

echo "다시 넣을 메시지 $count건 ($svc, $topic)"
echo "$selected" | jq -r '
    (["위치", "원래 토픽", "키(주문·회차 id)", "실패 원인"] | @tsv),
    (.[] | ["\(.partition):\(.offset)", .originalTopic // "-", .key // "-", ((.exception // "-") | gsub("\n"; " ") | .[0:100])] | @tsv)' \
    | column -t -s $'\t'
confirm

ids=$(echo "$selected" | jq -r '[.[] | "\(.partition):\(.offset)"] | join(",")')
compose exec -T "$svc" curl -fsS -X POST "$base" -H 'Content-Type: application/json' -d "{\"offsets\":\"$ids\"}" | jq .
