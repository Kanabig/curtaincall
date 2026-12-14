#!/bin/bash
# DLT에 쌓인 메시지의 DLT 토픽, 원래 위치, 키(주문·회차 id), 실패 원인을 서비스별로 보여 준다.
# 읽기만 하고 오프셋도 메시지도 건드리지 않는다.
#
# queue는 /actuator/dlt가 없어 kafka 컨테이너에서 직접 읽고, 원래 위치와 실패 원인 없이 위치·키·값만 보여 준다.
#
# 사용법: scripts/dlt-inspect.sh [-p compose 프로젝트] [-f compose 파일] [-n 최대 건수] [서비스...]
#   서비스 기본값: event reservation payment queue
# 전제: compose가 떠 있고 jq가 있다. event·reservation·payment는 컨테이너 안의 /actuator/dlt를 curl로 부른다.
set -euo pipefail

PROJECT="" FILE="compose.yml" LIMIT=100
while getopts "p:f:n:" opt; do
    case "$opt" in
        p) PROJECT="$OPTARG" ;;
        f) FILE="$OPTARG" ;;
        n) LIMIT="$OPTARG" ;;
        *) sed -n 2,10p "$0"; exit 2 ;;
    esac
done
shift $((OPTIND - 1))
SERVICES=("$@")
[ "${#SERVICES[@]}" -gt 0 ] || SERVICES=(event reservation payment queue)

port_of() {
    case "$1" in
        event) echo 8082 ;;
        reservation) echo 8084 ;;
        payment) echo 8085 ;;
        *) echo "지원하지 않는 서비스: $1 (event, reservation, payment, queue)" >&2; return 1 ;;
    esac
}
compose() { docker compose ${PROJECT:+-p "$PROJECT"} -f "$FILE" "$@"; }

. "$(dirname "$0")/dlt-kafka-lib.sh"

for svc in "${SERVICES[@]}"; do
    if [ "$svc" = queue ]; then
        echo "== $svc"
        found=0
        for topic in $QUEUE_DLT_TOPICS; do
            entries=$(kafka_read "$topic") || exit 1
            [ -z "$entries" ] || entries=$(head -n "$LIMIT" <<< "$entries")
            [ -n "$entries" ] || continue
            found=1
            echo "-- $topic ($(wc -l <<< "$entries")건)"
            kafka_table <<< "$entries"
        done
        [ "$found" = 1 ] || echo "DLT 메시지 없음"
        continue
    fi
    port=$(port_of "$svc")
    base="http://localhost:$port/actuator/dlt"
    topics=$(compose exec -T "$svc" curl -fsS "$base" | jq -r '.[]')
    echo "== $svc"
    found=0
    for topic in $topics; do
        # 토픽이 아직 없으면 조회가 실패한다. 메시지가 없는 것으로 본다
        entries=$(compose exec -T "$svc" curl -fsS "$base/$topic?limit=$LIMIT" 2> /dev/null || echo '[]')
        n=$(echo "$entries" | jq 'length')
        [ "$n" -gt 0 ] || continue
        found=1
        echo "-- $topic ($n건)"
        echo "$entries" | jq -r '
            (["위치(파티션:오프셋)", "원래 토픽", "키(주문·회차 id)", "시각", "실패 원인"] | @tsv),
            (.[] | ["\(.partition):\(.offset)", .originalTopic // "-", .key // "-",
                    (.timestamp / 1000 | todate), ((.exception // "-") | gsub("\n"; " ") | .[0:120])] | @tsv)' \
            | column -t -s $'\t'
    done
    [ "$found" = 1 ] || echo "DLT 메시지 없음"
done
