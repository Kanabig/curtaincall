# frontend

React + Vite + TypeScript. 개발 서버는 `npm run dev`(`/api`를 gateway로 프록시, `GATEWAY_URL`로 바꾼다), 검사는 `npm run lint`, `npm test`, `npm run build`.

## 브라우저 E2E와 렌더링 측정

`e2e/`에 Playwright 시험이 있다. 의존성은 `e2e/package.json`에 따로 두고 앱 빌드와 섞지 않는다. 호스트에 브라우저를 깔지 않고 Playwright 이미지(`@playwright/test`와 같은 1.55)로 돌린다. CI에서는 `E2E` 워크플로(dev push, main 대상 PR, 수동 실행)가 `.env.example` 기본값으로 compose를 띄워 돌린다. 실패하면 Playwright 리포트와 compose 로그가 artifact로 남는다.

로컬 실행은 `compose.demo.yml`, `compose.round.yml`을 얹어 `ROUND_BOTS=10`으로 띄운 스택이 전제다. compose를 띄운 뒤(다른 프로젝트와 같이 쓰면 `FRONTEND_HOST_PORT`를 나눈다) 실행한다.

```
ROUND_BOTS=10 docker compose -f compose.yml -f compose.demo.yml -f compose.round.yml up -d --build --wait
FRONTEND_URL=http://localhost:5173 frontend/e2e/run.sh          # E2E
FRONTEND_URL=http://localhost:5173 frontend/e2e/run.sh bench    # 1만 석 렌더링 측정
```

- 취소표 시험은 round를 `ROUND_BOTS=50 ROUND_RELEASE=60s`로 다시 띄우고 `E2E_BOTS=1 frontend/e2e/run.sh -g '취소표를 잡아'`로 따로 돌린다. 매진이 안 난 라운드는 건너뛰고 세 라운드까지 다시 참가한다.
- E2E는 루트가 연습 입구인지, 옛 경로가 404 안내로 가는지 확인한다.
- 측정은 API를 route mock으로 대체하고 프로덕션 build를 서빙하는 frontend 컨테이너만 쓴다. 100x100 격자(셀 14px), 점유 2000·판매 3000, 1280x800, 새 컨텍스트 `RUNS`회(기본 10)마다 canvas 전체 그리기, 3초 스크롤의 프레임 간격, 클릭부터 재그리기 완료까지를 재서 p50·p95·max를 출력한다. 시간에 민감하므로 다른 Docker 작업이 없을 때 돌린다.
