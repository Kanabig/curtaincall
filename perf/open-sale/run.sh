#!/bin/bash
# 판매 오픈 부하 측정. 사용법:
#   perf/open-sale/run.sh flow [프로젝트 이름]            1만 명 진입부터 결제까지(MODE=flow)
#   perf/open-sale/run.sh nfr7 [프로젝트 이름]            예매 API 응답 시간, 폴링 유무 비교(MODE=nfr7, POLLERS로 폴링 수)
# 환경변수(기본값): USERS=10000 ADMISSION=50 MAX_ACTIVE=300 OPEN_DELAY=120(오픈까지 초)
#   nfr7: BOOK_RATE=50 DURATION=60s POLLERS=0
#   FRESH=1 이면 볼륨까지 지우고 처음부터 띄운다(기본). 0이면 떠 있는 스택에 회차만 새로 만든다.
# 측정 전에 다른 세션의 Docker 테스트가 멈춰 있어야 하고, 측정은 flock /tmp/curtaincall-bench.lock 아래에서 돌린다.
# 결과는 perf/open-sale/results/<모드>-<시각>/ 에 남는다(커밋하지 않는다).
set -euo pipefail

MODE="${1:?flow 또는 nfr7}"
PROJECT="${2:-bench}"
USERS="${USERS:-10000}"
ADMISSION="${ADMISSION:-50}"
OPEN_DELAY="${OPEN_DELAY:-120}"
FRESH="${FRESH:-1}"
POLLERS="${POLLERS:-0}"
if [ "$MODE" = "nfr7" ]; then
    # 예매 사용자 전원이 입장해야 하고, 그 뒤에 들어온 폴링 사용자는 대기해야 하므로 입장 상한을 예매 사용자 수에 맞춘다
    [[ "${DURATION:-60s}" =~ ^[0-9]+s$ ]] || { echo "nfr7의 DURATION은 초 단위(예: 60s)로 준다" >&2; exit 2; }
    DURATION_S="${DURATION:-60s}"
    BOOKERS=$(( ${BOOK_RATE:-50} * (${DURATION_S%s} + 1) ))
    MAX_ACTIVE="${MAX_ACTIVE:-$BOOKERS}"
    [ "$MAX_ACTIVE" -ge "$BOOKERS" ] || { echo "nfr7의 MAX_ACTIVE는 예매 사용자 수(${BOOKERS}) 이상이어야 한다" >&2; exit 2; }
fi
MAX_ACTIVE="${MAX_ACTIVE:-300}"
K6_IMAGE="grafana/k6:2.4.0"

cd "$(dirname "$0")/../.."
set -a; . ./.env; set +a
# 이미지를 커밋 SHA로 태그해 다른 프로젝트의 빌드에 덮어써지지 않게 한다. 작업 트리가 더럽거나 추적하지 않는 소스가 있으면 SHA와 이미지가 어긋나므로 멈춘다
if [ -n "$(git status --porcelain --untracked-files=no)" ] && [ "${ALLOW_DIRTY:-0}" != "1" ]; then
    echo "작업 트리에 커밋하지 않은 변경이 있다. 커밋하거나 ALLOW_DIRTY=1로 실행한다" >&2; exit 1
fi
export IMAGE_TAG="$(git rev-parse --short=7 HEAD)"
OUT="perf/open-sale/results/${MODE}-$(date +%m%d-%H%M%S)${TAG:+-$TAG}"
mkdir -p "$OUT"
compose() { docker compose -p "$PROJECT" -f compose.yml -f perf/open-sale/compose.perf.yml "$@"; }
mysql_root() { compose exec -T mysql sh -c "mysql -uroot -p\"\$MYSQL_ROOT_PASSWORD\" $* 2>/dev/null"; }
inside() { docker run --rm --network "${PROJECT}_default" curlimages/curl:8.11.1 -s "$@"; }

if [ "$FRESH" = "1" ]; then
    compose down -v --remove-orphans > /dev/null 2>&1 || true
    compose up -d --build --wait
else
    compose up -d --wait
fi

GW_PORT="$(compose port gateway 8080 | sed 's/.*://')"
GW="http://localhost:${GW_PORT}"
login="$(curl -fs -X POST "$GW/api/v1/auth/login" -H 'Content-Type: application/json' \
    -d "{\"email\":\"${ADMIN_EMAIL}\",\"password\":\"${ADMIN_PASSWORD}\"}")"
ADMIN_TOKEN="$(echo "$login" | sed 's/.*"accessToken":"\([^"]*\)".*/\1/')"
admin() { curl -fs -H "Authorization: Bearer $ADMIN_TOKEN" -H 'Content-Type: application/json' "$@"; }

# 1만 석 좌석 템플릿(PERF10K@1, 100열 x 100석)으로 회차 생성. 오픈 시각은 지금부터 OPEN_DELAY초 뒤
OPEN_AT_MS=$(( ($(date +%s) + OPEN_DELAY) * 1000 ))
OPEN_AT_ISO="$(date -d "@$((OPEN_AT_MS / 1000))" +%Y-%m-%dT%H:%M:%S%:z)"
START_AT_ISO="$(date -d "@$((OPEN_AT_MS / 1000 + 30 * 86400))" +%Y-%m-%dT%H:%M:%S%:z)"
admin -X POST "$GW/api/v1/admin/sessions" -H "Idempotency-Key: $(cat /proc/sys/kernel/random/uuid)" \
    -d "{\"layoutKey\":\"PERF10K@1\",\"startAt\":\"${START_AT_ISO}\",\"saleOpenAt\":\"${OPEN_AT_ISO}\",\"prices\":[{\"grade\":\"전석\",\"price\":10000}],\"admissionPerSecond\":${ADMISSION},\"maxActiveUsers\":${MAX_ACTIVE}}" \
    | tee "$OUT/session.json"
echo
SESSION_ID="$(sed 's/.*"sessionId":\([0-9]*\).*/\1/' "$OUT/session.json")"

# reservation이 재고 10,000석을 만들 때까지 기다린다
for _ in $(seq 1 120); do
    READY="$(echo "SELECT COUNT(*) FROM session_stock WHERE session_id=${SESSION_ID} AND status='READY'" | mysql_root -N reservation_db | tr -d '[:space:]')"
    [ "$READY" = "1" ] && break
    sleep 2
done
[ "$READY" = "1" ] || { echo "재고 준비 실패" >&2; exit 1; }
SEAT_BASE="$(echo "SELECT MIN(seat_id) FROM seat_inventory WHERE session_id=${SESSION_ID}" | mysql_root -N reservation_db | tr -d '[:space:]')"

scrape() { # <서비스> <관리 포트> <파일>
    compose exec -T "$1" curl -fs "http://localhost:$2/actuator/prometheus" > "$3" 2>/dev/null || true
}
snapshot() { # <접미사>
    scrape gateway 8089 "$OUT/prom-gateway-$1.txt"; scrape queue 8083 "$OUT/prom-queue-$1.txt"
    scrape reservation 8084 "$OUT/prom-reservation-$1.txt"; scrape payment 8085 "$OUT/prom-payment-$1.txt"
    compose exec -T redis redis-cli INFO commandstats > "$OUT/redis-commandstats-$1.txt" 2>/dev/null || true
    compose exec -T redis redis-cli INFO stats > "$OUT/redis-stats-$1.txt" 2>/dev/null || true
}

{
    echo "commit:     $(git rev-parse HEAD)  image_tag=$IMAGE_TAG"
    echo "mode=$MODE project=$PROJECT users=$USERS admissionPerSecond=$ADMISSION maxActiveUsers=$MAX_ACTIVE pollers=$POLLERS"
    echo "seat_status_ttl=${CURTAINCALL_SEAT_STATUS_CACHE_TTL:-500ms} hold_attempts=${MAX_HOLD_ATTEMPTS:-10} spread_ms=${SPREAD_MS:-1000} pg_delay_ms=${PG_DELAY_MS:-0} pg_timeout_rate=${PG_TIMEOUT_RATE:-0} approval_bulkhead=${PAYMENT_PG_MAXCONCURRENTAPPROVALS:-50}/${PAYMENT_PG_APPROVALMAXWAIT:-1s} ip_limit=${RATE_LIMIT_IP_PER_SECOND:-off} entry_only=${ENTRY_ONLY:-0} direct_queue=${DIRECT_QUEUE:-0}"
    echo "session=$SESSION_ID seat_base=$SEAT_BASE open_at=$OPEN_AT_ISO"
    echo "host:       $(nproc) cpu, $(free -m | awk '/Mem:/{print $2" MB total, "$7" MB available"}'), $(uname -sr)"
    echo "load avg:   $(cut -d' ' -f1-3 /proc/loadavg)"
    echo "k6:         $K6_IMAGE"
    echo "containers:"; docker ps --format '  {{.Names}}  {{.Image}}'
    echo "top cpu processes:"; ps -eo pcpu,comm --sort=-pcpu | head -8 | sed 's/^/  /'
} | tee "$OUT/env.txt"

if [ -n "${PG_DELAY_MS:-}" ] || [ -n "${PG_TIMEOUT_RATE:-}" ]; then
    # 가짜 PG 승인 지연 주입(payment Bulkhead 거절 비율을 보려는 실행)
    inside -X PUT http://mock-pg:8090/pg/admin/faults -H 'Content-Type: application/json' \
        -d "{\"delayMs\":${PG_DELAY_MS:-0},\"failureRate\":0,\"timeoutRate\":${PG_TIMEOUT_RATE:-0},\"dropResponseRate\":0}" | tee "$OUT/pg-faults.txt"; echo
fi
snapshot before
docker stats --no-stream --format '{{.Name}} cpu={{.CPUPerc}} mem={{.MemUsage}}' > "$OUT/stats-idle.txt"
( while sleep 5; do date +%T; docker stats --no-stream --format '{{.Name}} cpu={{.CPUPerc}} mem={{.MemUsage}}'; echo '--'; done > "$OUT/stats-load.txt" ) &
SAMPLER=$!
( while sleep 5; do cut -d' ' -f1-3 /proc/loadavg; done > "$OUT/loadavg.txt" ) &
LOADAVG=$!
# 소비 lag(Kafka consumer lag 합)와 outbox 미발행 행 수의 피크를 보려고 5초마다 남긴다
( while sleep 5; do
    for svc in queue:8083 reservation:8084 payment:8085; do
        lag=$(compose exec -T "${svc%%:*}" curl -fs "http://localhost:${svc##*:}/actuator/prometheus" 2>/dev/null \
            | awk '/^kafka_consumer_fetch_manager_records_lag\{/{s+=$NF} END{print s+0}')
        echo "$(date +%T) ${svc%%:*} consumer_lag=$lag"
    done
    gauge=$(compose exec -T reservation curl -fs http://localhost:8084/actuator/prometheus 2>/dev/null | awk '/^outbox_unpublished[{ ]/{s+=$NF} END{print s+0}')
    dlt=$(compose exec -T reservation curl -fs http://localhost:8084/actuator/prometheus 2>/dev/null | awk '/^outbox_consumer_dlt/ && !/^#/{s+=$NF} END{print s+0}')
    echo "$(date +%T) seats $(echo "SELECT CONCAT('held=', SUM(status='HELD'), ' sold=', SUM(status='SOLD')) FROM seat_inventory WHERE session_id=${SESSION_ID}" | mysql_root -N reservation_db | tr -d '\r')"
    echo "$(date +%T) queue active=$(compose exec -T redis redis-cli ZCARD "q:${SESSION_ID}:active" | tr -d '[:space:]') waiting=$(compose exec -T redis redis-cli ZCARD "q:${SESSION_ID}:waiting" | tr -d '[:space:]')"
    echo "$(date +%T) reservation outbox_unpublished_db=$(echo 'SELECT COUNT(*) FROM outbox WHERE published_at IS NULL' | mysql_root -N reservation_db | tr -d '[:space:]') gauge=$gauge dlt=$dlt"
  done > "$OUT/lag.txt" ) &
LAGSAMPLER=$!
# payment의 승인 Bulkhead 여유, 서킷, 스레드, DB 커넥션을 2초마다 남긴다
( while sleep 2; do
    compose exec -T payment curl -fs http://localhost:8085/actuator/prometheus 2>/dev/null | awk -v t="$(date +%T)" '
        /^resilience4j_bulkhead_available_concurrent_calls\{.*pg-approval/ {avail=$NF}
        /^resilience4j_circuitbreaker_state\{.*pg-approval.*state="open"/ {open=$NF}
        /^jvm_threads_live_threads/ {threads=$NF}
        /^hikaricp_connections_active/ {db=$NF}
        END {print t, "approval_available=" avail, "circuit_open=" open, "jvm_threads=" threads, "db_active=" db}'
  done > "$OUT/payment-sampler.txt" ) &
PAYSAMPLER=$!
trap 'kill $SAMPLER $LOADAVG $LAGSAMPLER $PAYSAMPLER 2>/dev/null || true' EXIT

innodb() { mysql_root -N -e "\"SELECT NAME, \\\`COUNT\\\` FROM information_schema.INNODB_METRICS WHERE NAME IN ('lock_deadlocks','lock_timeouts','trx_rseg_history_len') ORDER BY NAME\""; }
innodb > "$OUT/innodb-before.txt" || true

docker run --rm --user "$(id -u):$(id -g)" --network "${PROJECT}_default" \
    -v "$PWD/perf/open-sale:/scripts:ro" -v "$PWD/$OUT:/out" \
    -e MODE="$MODE" -e BASE_URL=http://gateway:8080 -e SESSION_ID="$SESSION_ID" -e OPEN_AT_MS="$OPEN_AT_MS" \
    -e ACCESS_SECRET="$JWT_ACCESS_SECRET" -e SEAT_BASE="$SEAT_BASE" \
    -e USERS="$USERS" -e POLLERS="$POLLERS" -e BOOK_RATE="${BOOK_RATE:-50}" -e DURATION="${DURATION:-60s}" \
    -e SPREAD_MS="${SPREAD_MS:-1000}" -e MAX_HOLD_ATTEMPTS="${MAX_HOLD_ATTEMPTS:-10}" -e ENTRY_ONLY="${ENTRY_ONLY:-0}" -e DIRECT_QUEUE="${DIRECT_QUEUE:-0}" -e THINK_MS="${THINK_MS:-1500}" -e MAX_WAIT_S="${MAX_WAIT_S:-900}" \
    "$K6_IMAGE" run /scripts/open-sale.js | tee "$OUT/k6.txt" || true

kill $SAMPLER $LOADAVG $LAGSAMPLER 2>/dev/null || true
snapshot after
innodb > "$OUT/innodb-after.txt" || true
# 교착 상대 SQL은 다음 교착이 나면 덮이므로 부하 직후에 남긴다
mysql_root -e "'SHOW ENGINE INNODB STATUS\\G'" > "$OUT/innodb-status.txt" || true
compose logs --no-color --since 30m queue gateway reservation payment 2>&1 | grep -E "WARN|ERROR" | sort | uniq -c | sort -rn | head -30 > "$OUT/log-warn-error.txt" || true

echo "--- 종료 후 정합성 (위반 수)"
sed "s/session_id = 1/session_id = ${SESSION_ID}/g; s/session_id=1/session_id=${SESSION_ID}/g" perf/seat-hold/verify.sql \
    | compose exec -T mysql sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" -t reservation_db 2>/dev/null' | tee "$OUT/verify.txt"
echo "--- 주문 단계 정합성 (위반 수, 확정 주문과 좌석 재고 대응)"
{ echo "SET @SID = ${SESSION_ID};"; cat perf/open-sale/verify.sql; } \
    | compose exec -T mysql sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" -t reservation_db 2>/dev/null' | tee "$OUT/verify-orders.txt"
# 위반 수가 0이 아니거나 검사가 돌지 않았으면 실패로 끝낸다. n은 verify.sql의 검사 행 수다(좌석 재고 5, 주문 4)
SEAT_VIOLATIONS="$(sed "s/session_id = 1/session_id = ${SESSION_ID}/g; s/session_id=1/session_id=${SESSION_ID}/g" perf/seat-hold/verify.sql \
    | compose exec -T mysql sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" -N reservation_db 2>/dev/null' | awk -F'\t' '{s+=$NF; n++} END{if (n==5) print s; else print "ERR"}')"
ORDER_VIOLATIONS="$({ echo "SET @SID = ${SESSION_ID};"; cat perf/open-sale/verify.sql; } \
    | compose exec -T mysql sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" -N reservation_db 2>/dev/null' | awk -F'\t' '{s+=$NF; n++} END{if (n==4) print s; else print "ERR"}')"
echo "SELECT status, COUNT(*) AS n FROM seat_inventory WHERE session_id=${SESSION_ID} GROUP BY status;
SELECT status, COUNT(*) AS n FROM orders GROUP BY status;
-- FAILED·EXPIRED 주문의 실패 사유별 건수(failure_code가 NULL이면 사유 미기록)
SELECT status, COALESCE(failure_code, '(미기록)') AS failure_code, COUNT(*) AS n FROM orders
    WHERE session_id=${SESSION_ID} AND status IN ('FAILED', 'EXPIRED') GROUP BY status, failure_code ORDER BY n DESC;" | compose exec -T mysql sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" -t reservation_db 2>/dev/null' | tee "$OUT/final-state.txt"
# 판정 뒤 검사 SQL을 다시 돌려 볼 수 있게 reservation 스키마와 데이터를 남긴다(결과 폴더, 커밋 안 함)
compose exec -T mysql sh -c 'mysqldump -uroot -p"$MYSQL_ROOT_PASSWORD" --single-transaction reservation_db 2>/dev/null' | gzip > "$OUT/reservation_db.sql.gz" || true
# 서비스 로그를 남기고(결과 폴더, 커밋 안 함) ERROR 수와 승인 미전송 사유별 WARN 수를 한 줄로 적는다
compose logs --no-color gateway queue reservation payment | gzip > "$OUT/service-logs.txt.gz" || true
zcat "$OUT/service-logs.txt.gz" | awk '
    / ERROR / {err++}
    /PG에 승인을 보내지 않았다.*reason=CIRCUIT_OPEN/ {circuit++}
    /PG에 승인을 보내지 않았다.*reason=BULKHEAD_FULL/ {bulkhead++}
    END {printf "log_error=%d approval_not_sent_circuit_open=%d approval_not_sent_bulkhead_full=%d\n", err, circuit, bulkhead}' \
    | tee "$OUT/log-summary.txt"
# ERROR 줄과 앞뒤 문맥(스택트레이스 포함)을 따로 남긴다. 이 줄 수가 0이 아니면 원인은 service-logs에서 찾는다
zcat "$OUT/service-logs.txt.gz" | grep -E -B5 -A30 ' ERROR ' > "$OUT/error-context.txt" || true
echo "결과: $OUT"
echo "정합성 위반 합: 좌석 재고 $SEAT_VIOLATIONS, 주문 $ORDER_VIOLATIONS" | tee "$OUT/violations.txt"
[ "$SEAT_VIOLATIONS" = "0" ] && [ "$ORDER_VIOLATIONS" = "0" ] || { echo "정합성 위반 또는 검사 실패" >&2; exit 1; }
# 점유가 거절되기만 하면 응답 시간은 예매를 잰 것이 아니고 정합성 위반도 0이라, 점유 결과로 따로 판정한다
if [ "$MODE" = "nfr7" ]; then perf/open-sale/check-holds.sh "$OUT/k6.txt"; fi
