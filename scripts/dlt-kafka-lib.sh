# /actuator/dlt가 없는 서비스(queue)의 DLT를 kafka 컨테이너의 콘솔 도구로 읽는다. dlt-inspect.sh, dlt-replay.sh가 source해서 쓴다.
# 호출하는 쪽에 compose 함수가 있어야 한다. 한 건은 "파티션<SEP>오프셋<SEP>키<SEP>값" 한 줄이다.
# 헤더는 읽지 않는다(예외 스택에 개행이 있어 줄 단위로 나눌 수 없다). 실패 원인은 서비스 로그에서 본다.
SEP=$'\x1f'
QUEUE_DLT_TOPICS="event.session.queue.DLT reservation.order.queue.DLT reservation.session.queue.DLT"
KAFKA_BIN=/opt/kafka/bin

# kafka_read <DLT 토픽>: 토픽이 없으면 아무것도 출력하지 않는다. 브로커에 닿지 못하면 1로 끝난다.
# $()로 부르면 set -e가 이어지지 않으므로 호출하는 쪽에서 종료 코드를 확인한다
kafka_read() {
    local topics raw
    topics=$(compose exec -T kafka $KAFKA_BIN/kafka-topics.sh --bootstrap-server localhost:9092 --list < /dev/null) || {
        echo "kafka에 연결하지 못했다. compose 프로젝트(-p)와 kafka 컨테이너 상태를 확인한다" >&2
        return 1
    }
    grep -qxF "$1" <<< "$topics" || return 0
    # 더 올 메시지가 없으면 timeout으로 끝나며 종료 코드가 0이 아니다
    raw=$(compose exec -T kafka $KAFKA_BIN/kafka-console-consumer.sh --bootstrap-server localhost:9092 --topic "$1" \
        --from-beginning --timeout-ms 8000 --formatter-property print.partition=true --formatter-property print.offset=true \
        --formatter-property print.key=true --formatter-property key.separator="$SEP" < /dev/null 2> /dev/null || true)
    # 값에 개행이 있는 메시지는 첫 줄만 남으므로 JSON 객체로 끝나지 않는 줄은 값을 비워 재투입에서 뺀다
    awk -F "$SEP" -v OFS="$SEP" '/^Partition:[0-9]+/ {
        sub(/^Partition:/, "", $1); sub(/^Offset:/, "", $2)
        if ($4 !~ /^\{.*\}$/) $4 = ""
        print $1, $2, $3, $4 }' <<< "$raw" | sort -t "$SEP" -k1,1n -k2,2n
}

# kafka_table: 표준 입력의 메시지를 목록으로 보여 준다
kafka_table() {
    awk -F "$SEP" 'BEGIN { print "위치(파티션:오프셋)\t키\teventType\t값" }
        { type = "-"
          if (match($4, /"eventType"[[:space:]]*:[[:space:]]*"[^"]*"/)) {
            type = substr($4, RSTART, RLENGTH - 1); sub(/^"eventType"[[:space:]]*:[[:space:]]*"/, "", type) }
          print $1 ":" $2 "\t" $3 "\t" type "\t" ($4 == "" ? "(JSON 객체가 아님, 재투입 불가)" : substr($4, 1, 120)) }' \
        | column -t -s $'\t'
}
