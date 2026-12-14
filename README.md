# curtaincall

공연 예매처 백엔드. 판매 대행 계약을 맺은 가상의 예매처를 전제로, 판매 오픈 시각에 몰리는 트래픽과 좌석 경쟁, 결제 실패 처리를 MSA 구조에서 다룬다.

- 1만 명이 동시에 들어오는 판매 오픈을 Redis 대기열과 입장 토큰으로 받는다
- 좌석 점유는 MySQL 조건부 UPDATE로 처리하고, 부하 중 초과 판매 0을 검증한다
- 결제는 오케스트레이션 Saga와 Outbox로 묶고, PG·Redis·외부 API 장애가 예매 경로로 번지지 않게 격리한다

서비스는 gateway, user, event, queue, reservation, payment로 나뉘고 서비스마다 DB 스키마를 따로 쓴다. 결제는 가짜 PG(mock-pg)와 연동한다. 예매 메일을 보내는 notification과 자연어 검색 변환 search-assist는 v1.0.0까지의 기능이고 이후 제거했다.

## 구조 선택

서비스 6개를 모노레포의 Gradle 멀티모듈로 나누고 서비스마다 DB 스키마와 계정을 따로 쓴다. 이 규모만 보면 모듈러 모놀리스가 더 현실적이다. 모듈 경계는 강제하면서 배포와 트랜잭션이 하나라 운영이 단순하고, 점유·주문·결제 일관성도 로컬 트랜잭션으로 끝난다. 그래도 MSA를 택한 이유는 Outbox, Saga, 멱등 소비, 장애 격리처럼 서비스 사이에서만 생기는 문제를 직접 다루기 위해서다. 같은 이유로 서비스를 3~4개로 줄이는 안도 버렸다. 데이터 소유와 이벤트 계약을 다룰 기회가 줄기 때문이다.

대가도 있다. 서비스마다 이미지, 설정, DB 계정이 늘고 네트워크 홉과 장애 지점이 늘며, 트랜잭션 하나면 될 일을 Outbox·Saga·보상으로 처리해 코드와 테스트가 커진다. 개발 PC 한 대에서 돌리므로 독립 배포와 독립 확장의 이점은 측정하지 못했다. 대신 분리의 효과는 대기열 부하가 예매 API에 주는 영향, PG 지연이 결제 밖 API에 주는 영향을 측정해 확인했다.

## 기술 스택

| 구분 | 사용 |
|---|---|
| 언어·프레임워크 | Java 21, Spring Boot 4.1, Spring Cloud 2025.1 |
| 저장소·메시징 | MySQL 8.4, Redis 8.0, Kafka 4.3 |
| 프론트 | React 19, Vite, TypeScript |
| 관측 | Prometheus, Grafana |
| 빌드·실행 | Gradle 멀티모듈, Docker Compose, GitHub Actions, GHCR |
| 테스트 | JUnit, Testcontainers, k6, Playwright |

## 개발 환경

- JDK 21. `./gradlew build`로 전체 빌드와 테스트를 돌린다(spotlessCheck, checkstyle 포함). 포맷은 `./gradlew spotlessApply`.
- IntelliJ는 palantir-java-format 플러그인을 켜야 에디터 포맷이 spotless와 같아진다.
- 구조: `services/*` 서비스, `libs/*` 공통 모듈, `build-logic` Gradle 컨벤션 플러그인, `frontend`, `perf/*` 부하·장애 측정 스크립트.

## 실행

```bash
cp .env.example .env
docker compose up -d --build --wait
```

- 브라우저에서 http://localhost:5173 을 연다.
- 서비스 지표는 Grafana(http://localhost:3000, admin / `.env`의 `GRAFANA_ADMIN_PASSWORD`)의 "서비스 공통 지표" 대시보드에서 본다.
- KOPIS API 키 없이 뜬다. 키가 없으면 KOPIS 호출 대신 저장한 응답 파일(fixture)을 읽는다. 단 키가 없으면 공연이 DB에 들어가지 않는다. 저장소의 샘플 공연 3건을 넣으려면 `.env`에 `KOPIS_BOOTSTRAP=true`를 두고 띄운다.
- 다른 공연으로 시험하려면 응답 파일을 저장하고 `KOPIS_FIXTURE_DIR`로 지정한다. 저장은 `KOPIS_API_KEY=... scripts/kopis-save.sh <디렉터리>`(호출 수 상한 `MAX_CALLS` 기본 50, 이미 받은 파일은 건너뜀. KOPIS 하루 100회 한도에서 event의 호출 장부와 별개로 센다. GNU date 필요). 디렉터리를 컨테이너에 마운트하고 그 컨테이너 안 경로를 `KOPIS_FIXTURE_DIR`에 쓴다. 저장한 응답에는 KOPIS 출처 표기 의무가 따른다.
- 화면 E2E는 `E2E` 워크플로가 키 없는 기본값으로 돌린다. 로컬 실행은 `frontend/README.md`를 본다.
- 빌드 없이 띄우려면 `.env`에 `IMAGE_REGISTRY=ghcr.io/kanabig/curtaincall`, `IMAGE_TAG=latest`를 넣고 `docker compose up -d --no-build --wait`.

## 시연 스택

라운드 엔진과 봇은 운영 스택과 따로 띄운다. 프로젝트 이름을 `demo`로 두어 DB·Kafka·Redis가 운영 스택과 분리되고, 호스트 포트가 같아 동시에 띄우지 않는다. 처음이라면 위 "실행"의 `cp .env.example .env`를 먼저 한다.

1. 공연 응답을 `./demo/kopis`에 준비한다. KOPIS 키가 있으면 `KOPIS_API_KEY=... scripts/kopis-save.sh ./demo/kopis`로 저장하고, 키가 없으면 저장소 샘플을 복사한다: `mkdir -p demo && cp -r services/event/src/main/resources/kopis/fixture demo/kopis`. 샘플 3건 중 등록할 수 있는 공연은 PF305720(70석) 하나다.
2. 기동한다.

```bash
docker compose -p demo -f compose.yml -f compose.demo.yml up -d --build --wait
docker compose -p demo -f compose.yml -f compose.demo.yml down -v   # 되돌리기
```

3. `.env`의 `ADMIN_EMAIL`, `ADMIN_PASSWORD`로 `/api/v1/auth/login`에서 토큰을 받아 `POST /api/v1/admin/performances`(`{"kopisId":"PF305720"}`)로 공연을 한 번 등록한다. 응답의 공연 ID를 `.env`의 `ROUND_PERFORMANCE_ID`에 넣고 round를 다시 띄운다(`docker compose -p demo -f compose.yml -f compose.demo.yml up -d round`). 이후 round가 라운드를 고정 주기로 순환한다. 대기실에서 회차를 만들고, 오픈 시각에 봇이 일반 예매와 같은 경로(대기열, 점유, 주문, 결제)로 겨루고, 매진되면 취소표 구간과 결과를 거쳐 판매를 중지하고 다음 대기실을 연다. 진행 중인 라운드는 `round_db.round`에서 본다.

<!-- 시연 GIF 위치 -->

- `compose.demo.yml`이 round, 봇 설정, event의 공연 적재 설정을 더한다. 대기실·오픈 최대 길이·매진 뒤 구간·결과 길이는 `ROUND_WAITING`(30s), `ROUND_OPEN`(120s), `ROUND_SOLD_OUT`(5s), `ROUND_RELEASE`(20s), `ROUND_RESULT`(20s)로, 목표 경쟁자 수는 `ROUND_BOTS`(50)로 바꾸고, 봇 수는 여기서 대기실이 끝날 때의 참가 사용자 수를 뺀 값이다. 참가자가 없으면 결과가 끝난 뒤 순환을 멈추고, 첫 참가 요청이 오면 대기실을 다시 연다. round를 다시 띄우면 DB 시각 기준으로 진행 중이던 라운드를 이어 가거나(오픈 전) 결과로 정리한다(오픈 뒤). 끝난 라운드의 회차는 최근 5개(`ROUND_CLEANUP_KEEP`)를 남기고 라운드가 끝날 때 전용 스레드에서 지우고(30초 주기 실행은 놓친 것을 거두는 안전망), 재고·주문·대기열 키는 회차 삭제 이벤트를 받아 각 서비스가 청크 단위로 정리한다. 라운드 행은 결과 보존 개수(100)를 넘으면, 삭제된 회차의 재고 마커는 7일이 지나면 지운다. 결제 기록은 시연 스택에서만 종결 뒤 7일(`ROUND_PAYMENT_RETENTION_AFTER`)이 지나면 지운다(`ROUND_PAYMENT_RETENTION_ENABLED`, 일반 스택은 끔).
- round용 DB 스키마와 계정은 MySQL 볼륨을 처음 만들 때 생긴다. 이전에 띄운 스택은 `down -v` 뒤 다시 띄우고, `.env`에 `ROUND_APP_PASSWORD`, `ROUND_FLYWAY_PASSWORD`(`.env.example` 참고)를 더한다.
- 봇은 한 컨테이너 IP로 gateway에 들어온다. 그래서 시연 스택은 gateway IP 한도를 초당 1000/버스트 2000(폴링 경로도 같은 값)으로 올린다. 운영 스택은 `application.yml`의 기본값(50/100, 폴링 100/200) 그대로라 두 스택의 한도가 다르다.
- 응답 디렉터리를 먼저 만들어 둔다. 없는 경로면 docker가 빈 디렉터리를 만들고 event는 오류 없이 공연 0건으로 뜬다. 공연 상태(예정·공연중·완료)는 저장한 값 그대로라서 저장한 직후에 쓰는 편이 좋다.
- 봇 300명이 한 번에 최대 4석을 잡는다고 보면 이론상 상한은 1,200석이지만, 실제로는 점유 포기(20%)와 충돌로 이보다 적게 잡는다. 그래서 객석이 수백 석을 넘는 공연장은 매진되지 않을 수 있고, 그때 연습은 오픈 3분 뒤(`maxRunMinutes`) 닫히며 매진까지 걸린 시간은 비어 있다. 측정은 70석 공연장에서만 했고 더 큰 공연장은 확인하지 못했다. 봇이 모두 끝난 뒤에도 좌석이 일부 남을 수 있다. 시연 공연은 객석 수를 보고 고른다.

## DLT 확인과 재처리

끝난 라운드의 회차 정리는 진행 중인 주문이 있으면 미룬다. 결제·환불 메시지가 재시도(1s, 2s, 4s)에 실패해 `{토픽}.DLT`로 가면 주문이 중간 상태에 머물러 정리가 계속 미뤄진다. 미룬 횟수가 `curtaincall.cleanup.postpone-warn-threshold`(기본 10)를 넘으면 reservation이 warn 로그를 남기고, 그런 회차 수가 `cleanup.stuck.sessions`로 노출된다.

1. 확인: `scripts/dlt-inspect.sh [-p 프로젝트]`. 서비스별 DLT의 원래 토픽, 키(주문 id 또는 회차 id), 실패 원인을 보여 준다. queue는 위치·키·eventType·값만 보여 주고 실패 원인은 queue 로그에서 본다.
2. 원인 조치: 실패 원인(DB 오류, 의존 서비스 장애 등)을 먼저 해소한다. 역직렬화 실패처럼 메시지 자체가 잘못된 것은 다시 넣어도 같은 DLT로 돌아온다.
3. 재처리: `scripts/dlt-replay.sh [-p 프로젝트] [-n 건수 | -o 파티션:오프셋,...] <서비스> <DLT 토픽>`. 대상 목록을 보여 주고 확인을 받은 뒤 원래 토픽으로 다시 넣는다. 원래 키·값과 업무 헤더를 유지하고 DLT 기록용 헤더만 뗀다(queue는 키·값만 넣는다).

여러 서비스가 읽는 토픽의 DLT는 `{토픽}.{서비스}.DLT`다. queue의 회차 닫기·삭제·매진 이벤트가 여기에 쌓이면 대기열에 반영되지 않은 것이므로 같은 방법으로 다시 넣는다. 삭제된 회차에 온 닫기·매진 이벤트와 오래된 이벤트는 무시된다. 다만 `event.session`, `reservation.session`은 compaction 토픽이라 다시 넣은 레코드가 그 회차의 마지막 값이 된다. 그 회차에 더 뒤의 이벤트가 이미 있으면 다시 넣지 않는다.

```bash
scripts/dlt-inspect.sh queue
scripts/dlt-replay.sh -o 0:3 queue event.session.queue.DLT
```

환불 응답이 reservation에서 실패해 `payment.payment.DLT`에 쌓였다면:

```bash
scripts/dlt-inspect.sh reservation
scripts/dlt-replay.sh -n 5 reservation payment.payment.DLT   # 주문이 REFUNDED가 되고 다음 정리 주기에 회차가 정리된다
```

소비자가 `processed_event`로 중복을 건너뛰므로 같은 메시지를 두 번 다시 넣어도 환불은 한 번만 반영된다.

## 데이터 출처

- 공연·공연장 정보: (재)예술경영지원센터 공연예술통합전산망(www.kopis.or.kr)
- 좌석 배치, 등급·가격, 회차, 판매 오픈 시각은 객석 수를 기준으로 만든 시연용 데이터다.

## 알려진 한계

- 부하·장애 측정은 PC 한 대에서 모든 서비스와 부하 생성기를 함께 띄워 했다. gateway를 여러 대로 늘린 측정은 하지 않았고, 이 조건에서 대기열 진입 p95는 목표(200ms)에 못 미친다.
- Redis에 장애가 나면 속도 제한을 확인할 수 없어 요청을 제한 없이 통과시킨다(fail-open). 그동안은 과도한 요청도 막지 못한다. Redis 장애가 예매 전체 장애로 번지지 않게 하려는 선택이다.
- PG 장애 중에 들어온 결제는 실패로 확정되기까지 최대 수십 분이 걸린다. 실제로 승인됐을 수 있는 결제를 실패로 처리하지 않으려고, 거래 조회로 PG에 거래가 없다는 것이 확인될 때까지 기다리기 때문이다.
