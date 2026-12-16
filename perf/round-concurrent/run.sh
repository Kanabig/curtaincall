#!/bin/bash
# 소·중·대 동시 순환 측정. 사용법: perf/round-concurrent/run.sh [프로젝트 이름]
# 환경변수: SCALES="SMALL MEDIUM LARGE"(입장시킬 크기) DURATION=초(기본 1500) FRESH=1(볼륨까지 지우고 시작)
#   KEEP_STACK=1(끝난 뒤 스택을 내리지 않는다) LOCK_WAIT_S=초(측정 락을 기다리는 시간, 기본 0) EXTRA_COMPOSE=추가 compose 파일
# 수집: logs/*.log(gateway·queue·payment·reservation·round 컨테이너 로그, 종료 시 저장), stats.csv(컨테이너 CPU·메모리, 약 2초 간격), phases.tsv(round 행 0.5초 폴링), prom-*.json(Prometheus 범위 쿼리)
# 결과는 perf/round-concurrent/results/<시각>/ 에 남기고 커밋하지 않는다.
set -euo pipefail
exec 9>/tmp/curtaincall-bench.lock
flock -w "${LOCK_WAIT_S:-0}" 9 || { echo "측정 락을 다른 세션이 쥐고 있다." >&2; exit 2; }
PROJECT="${1:-r347}"
DURATION="${DURATION:-1500}"
FRESH="${FRESH:-1}"
cd "$(dirname "$0")/../.."
set -a; . ./.env; set +a
# .env 값에 영향받지 않게 봇 수를 기본값으로 고정한다
export ROUND_BOTS=50 ROUND_MEDIUM_BOTS=800 ROUND_LARGE_BOTS=3000
export IMAGE_TAG="$(git rev-parse --short=7 HEAD)"
OUT="perf/round-concurrent/results/$(date +%m%d-%H%M%S)"
mkdir -p "$OUT"
compose() { docker compose -p "$PROJECT" -f compose.yml -f compose.demo.yml -f compose.round.yml ${EXTRA_COMPOSE:+-f $EXTRA_COMPOSE} "$@"; }

# 종료·실패 어느 쪽이든 백그라운드 수집을 멈추고 스택을 내린다(up 실패도 포함)
cleanup() {
    kill $(jobs -p) 2>/dev/null || true
    # 스택을 내리면 로그가 사라지므로 먼저 저장한다(실패한 실행도 포함)
    mkdir -p "$OUT/logs"
    for SVC in gateway queue payment reservation round; do
        for CID in $(compose ps -a -q "$SVC" 2>/dev/null); do docker logs -t "$CID" > "$OUT/logs/$SVC.log" 2>&1 || true; done
    done
    pkill -f -- "-p $PROJECT .*exec -T mysql" 2>/dev/null || true
    if [ "${KEEP_STACK:-0}" != "1" ]; then compose down -v --remove-orphans >/dev/null 2>&1 || true; fi
}
trap cleanup EXIT

if [ "$FRESH" = "1" ]; then compose down -v --remove-orphans >/dev/null 2>&1 || true; fi
compose up -d --build --wait
{ echo "commit=$IMAGE_TAG"; date -u +%FT%TZ; uptime; docker ps --format '{{.Names}}'; } > "$OUT/env.txt"
START=$(date +%s)

# 대기실 참가자: 크기마다 게스트 하나가 입장하고 heartbeat를 보낸다(참가자가 없으면 엔진이 순환을 멈춘다)
GW="http://localhost:${GATEWAY_HOST_PORT:-8080}"
for SC in ${SCALES:-SMALL MEDIUM LARGE}; do
  (
    TOKEN="$(curl -fs -X POST "$GW/api/v1/auth/guest" -H 'Content-Type: application/json' -d "{\"nickname\":\"meas-$SC\"}" | sed 's/.*"accessToken":"\([^"]*\)".*/\1/')"
    curl -fs -X POST "$GW/api/v1/rounds/lobby/join?scale=$SC" -H "Authorization: Bearer $TOKEN" >/dev/null
    while true; do sleep 5; curl -s -X POST "$GW/api/v1/rounds/lobby/heartbeat?scale=$SC" -H "Authorization: Bearer $TOKEN" >/dev/null || true; done
  ) 9>&- &
done

# round 행 폴링(mysql 컨테이너 안에서 돌린다)
compose exec -T mysql sh -c 'while true; do mysql -uroot -p"$MYSQL_ROOT_PASSWORD" -N -B -e "SELECT NOW(6), id, scale, phase, phase_ends_at, sale_open_at, IFNULL(sold_out_at,\"\"), IFNULL(ended_at,\"\"), IFNULL(outcome,\"\") FROM round_db.round ORDER BY id" 2>/dev/null; sleep 0.5; done' > "$OUT/phases.tsv" 9>&- &
POLL=$!
# 컨테이너 CPU·메모리
( while true; do
    docker stats --no-stream --format "$(date +%s.%N),{{.Name}},{{.CPUPerc}},{{.MemUsage}}" $(compose ps -q) 2>/dev/null
  done ) > "$OUT/stats.csv" 9>&- &
STATS=$!
sleep "$DURATION"
kill $POLL $STATS 2>/dev/null || true
END=$(date +%s)
PROM="$(compose port prometheus 9090 | sed 's/.*://')"
q() { curl -fs -G "http://localhost:$PROM/api/v1/query_range" --data-urlencode "query=$1" --data-urlencode "start=$START" --data-urlencode "end=$END" --data-urlencode "step=5"; }
q 'sum by (le)(http_server_requests_seconds_bucket{application="reservation",uri=~".*holds"})' > "$OUT/prom-hold-buckets.json" || true
echo "$START $END" > "$OUT/window.txt"
# 라운드 요약(크기별 매진·확정 수). 스택을 내리기 전에 남긴다
compose exec -T mysql sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" -B -e "SELECT round_id, scale, outcome, sold_out_millis, bot_count, confirmed_count, refunded_count, cancelled_count, missed_count FROM round_db.round_summary ORDER BY round_id" 2>/dev/null' > "$OUT/round-summary.tsv" || true
compose logs --no-color --since "$((END-START))s" round gateway reservation queue 2>&1 | grep -E -A15 "WARN|ERROR" | cut -c1-300 > "$OUT/warn.log" || true
echo "결과: $OUT"
