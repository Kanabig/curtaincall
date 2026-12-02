import { defineConfig, devices } from '@playwright/test'

// BASE_URL: compose의 frontend(nginx). /api는 같은 origin으로 gateway에 프록시된다.
// 같은 시험을 모바일(하단 메뉴)과 PC(상단 메뉴) 폭에서 한 번씩 돌린다. 셀렉터는 접근성 이름 기준이라 폭별로 갈라지지 않는다.
export default defineConfig({
  testDir: './tests',
  timeout: 180_000,
  expect: { timeout: 20_000 },
  fullyParallel: false,
  workers: 1,
  retries: 0,
  reporter: process.env.CI ? [['list'], ['html', { open: 'never' }]] : [['list']],
  use: {
    baseURL: process.env.BASE_URL ?? 'http://localhost:5173',
    locale: 'ko-KR',
    timezoneId: 'Asia/Seoul',
    trace: 'retain-on-failure',
  },
  projects: [
    // 터치 입력(hasTouch)이어도 좌석 선택은 pointer 이벤트라 같은 경로를 탄다
    { name: 'mobile', use: { ...devices['Desktop Chrome'], viewport: { width: 390, height: 844 }, hasTouch: true, isMobile: true } },
    { name: 'pc', use: { ...devices['Desktop Chrome'], viewport: { width: 1280, height: 900 } } },
  ],
})
