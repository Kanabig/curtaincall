import { expect, test, type Page } from '@playwright/test'
import { admit, guestToken, seatMap, seatStatus, sleep, tryHold, type SeatRow } from './api'

// 라운드 엔진이 고정 주기로 돌고 있는 compose 위에서 돌린다(대기실 → 오픈 → 매진 → 취소표 → 결과).
// E2E_BOTS=1이면 봇이 있는 스택이다. 봇이 좌석을 빠르게 채우므로 확정·환불 시험은 봇 없는 스택(기본)에서,
// 취소표 시험은 봇 있는 스택에서만 돈다.
const WITH_BOTS = process.env.E2E_BOTS === '1'
const CELL = 14
const ROUND_WAIT = 240_000

test.describe.configure({ mode: 'serial' })
test.beforeEach(({}, info) => {
  test.skip(info.project.name !== 'pc', '라운드 한 번이 길어 PC 폭에서만 돈다')
})

function nick(tag: string) {
  return `e2e${tag}${Date.now().toString(36).slice(-6)}`
}

/** 입구에서 닉네임으로 참가하고, 대기실을 지나 오픈되면 대기열로 넘어간 회차 ID를 돌려준다. */
async function joinRound(page: Page, nickname: string): Promise<number> {
  await page.goto('/')
  await page.getByLabel('닉네임').fill(nickname)
  await page.getByRole('button', { name: '연습 참가하기' }).click()
  await expect(page).toHaveURL(/\/lobby$/)
  await expect(page.getByText('이번 라운드')).toBeVisible()
  await expect(page).toHaveURL(/\/(queue|sessions)\/\d+/, { timeout: ROUND_WAIT })
  return Number(/\/(?:queue|sessions)\/(\d+)/.exec(page.url())![1])
}

async function accessToken(page: Page): Promise<string> {
  const raw = await page.evaluate(() => localStorage.getItem('curtaincall.tokens'))
  return JSON.parse(raw!).accessToken
}

/** 좌석 화면의 캔버스에서 좌석 하나를 눌러 선택한다. */
async function clickSeat(page: Page, s: SeatRow) {
  const sectionButton = page.getByRole('button', { name: new RegExp(`^${s.floor}층 ${s.section}구역`) })
  if (await sectionButton.count()) await sectionButton.first().click()
  const canvas = page.getByLabel('좌석 배치도')
  await expect(canvas).toBeVisible()
  const attr = async (name: string) => Number(await canvas.getAttribute(name))
  const box = (await canvas.boundingBox())!
  const k = box.width / (await attr('data-content-w'))
  const x = ((await attr('data-gutter')) + (s.x - (await attr('data-origin-x'))) * CELL + CELL / 2) * k
  const y = ((s.y - (await attr('data-origin-y'))) * CELL + CELL / 2) * k
  await canvas.click({ position: { x, y } })
}

/** 좌석 하나를 골라 점유한다. 다른 참가자가 먼저 잡으면 호출한 쪽이 다른 좌석으로 다시 부른다. */
async function holdOne(page: Page, s: SeatRow) {
  await expect(page.getByRole('heading', { name: '좌석 선택' })).toBeVisible()
  await clickSeat(page, s)
  await expect(page.getByText(/선택 1석/)).toBeVisible({ timeout: 3000 })
  await page.getByRole('button', { name: '1석 선택 완료' }).click()
  await expect(page.getByText(/점유한 좌석 1석/)).toBeVisible({ timeout: 10_000 })
}

async function openCheckout(page: Page) {
  await page.getByRole('button', { name: '결제하기' }).click()
  await expect(page.getByRole('heading', { name: '주문 확인' })).toBeVisible()
  await expect(page.getByRole('button', { name: '결제하기' })).toBeEnabled({ timeout: 15_000 })
}

/** 결과 화면이 열릴 때까지(라운드가 결과 구간에 들어갈 때까지) 다시 확인을 누른다. */
async function openResult(page: Page) {
  await page.goto('/result')
  await expect(async () => {
    if (await page.getByRole('heading', { name: '아직 볼 결과가 없어요' }).isVisible()) {
      await page.getByRole('button', { name: '다시 확인' }).click()
      await sleep(3000)
    }
    await expect(page.getByRole('heading', { name: '아직 볼 결과가 없어요' })).toHaveCount(0)
    await expect(page.getByRole('heading').first()).toBeVisible()
  }).toPass({ timeout: ROUND_WAIT, intervals: [3000] })
}

test('입구부터 결제, 결과까지 한 라운드를 끝낸다', async ({ page }) => {
  test.skip(WITH_BOTS, '봇이 있으면 좌석 경쟁이 심해 확정 시험이 흔들린다')
  test.setTimeout(480_000)
  const sessionId = await joinRound(page, nick('ok'))

  await test.step('대기열을 지나 좌석 화면이 열린다', async () => {
    await expect(page).toHaveURL(new RegExp(`/sessions/${sessionId}/seats$`), { timeout: 60_000 })
  })
  await test.step('좌석을 점유하고 결제하면 확정된다', async () => {
    const seats = await seatMap(sessionId)
    expect(seats.length).toBeGreaterThan(0)
    await holdOne(page, seats[0])
    await openCheckout(page)
    await page.getByRole('button', { name: '결제하기' }).click()
    await expect(page.getByRole('heading', { name: '좌석을 확정했어요' })).toBeVisible({ timeout: 60_000 })
  })
  await test.step('라운드가 끝나면 결과에서 성공으로 보인다', async () => {
    await openResult(page)
    await expect(page.getByRole('heading', { name: /결제를 마쳤어요|예매에 성공했어요/ })).toBeVisible()
  })
})

test('결제 승인 중 점유가 끝나 다른 참가자가 좌석을 가져가면 환불된다', async ({ page }) => {
  test.skip(WITH_BOTS, '봇이 있으면 경쟁 참가자가 섞여 환불 시점이 흔들린다')
  test.setTimeout(480_000)
  const sessionId = await joinRound(page, nick('rf'))
  await expect(page).toHaveURL(new RegExp(`/sessions/${sessionId}/seats$`), { timeout: 60_000 })

  // 경쟁 참가자: 입장해 두고, 점유가 끝나는 순간 같은 좌석을 노린다
  const rival = await guestToken(nick('rv'))
  const rivalEntry = await admit(rival, sessionId)
  const seats = await seatMap(sessionId)
  const target = seats[1]

  await holdOne(page, target)
  await openCheckout(page)
  // 승인 지연(수 초)보다 점유 잔여가 짧을 때 결제를 시작한다. 결제 시작 최소 잔여보다는 길어야 한다
  const timer = page.getByRole('timer', { name: '좌석 점유 남은 시간' })
  await expect(timer).toHaveText(/0:03$/, { timeout: 30_000 })
  const taken = (async () => {
    const deadline = Date.now() + 20_000
    while (Date.now() < deadline) {
      if (await tryHold(rival, sessionId, rivalEntry, target.seatId)) return true
      await sleep(200)
    }
    return false
  })()
  await page.getByRole('button', { name: '결제하기' }).click()
  expect(await taken).toBe(true)
  await expect(page.getByRole('heading', { name: /좌석을 잃어 환불/ })).toBeVisible({ timeout: 60_000 })
  await expect(page.getByRole('heading', { name: '좌석을 잃어 환불됐어요' })).toBeVisible({ timeout: 60_000 })

  await openResult(page)
  await expect(page.getByRole('heading', { name: '결제 중 좌석을 놓쳤어요' })).toBeVisible()
})

test('매진된 뒤 나온 취소표를 잡아 결제한다', async ({ page }) => {
  test.skip(!WITH_BOTS, '취소 봇이 있는 스택(E2E_BOTS=1)에서만 돈다')
  test.setTimeout(480_000)
  const sessionId = await joinRound(page, nick('tk'))
  await expect(page).toHaveURL(new RegExp(`/(sessions/${sessionId}/seats|queue/${sessionId})$`), { timeout: 60_000 })

  // 입장한 채로 좌석을 고르지 않고 매진을 기다린다. 취소표 구간에 봇이 예매를 취소하면 좌석이 풀린다
  await test.step('매진 안내가 보인다', async () => {
    const soldOut = page.getByRole('status').filter({ hasText: /매진됐어요|남은 좌석이 없어요/ })
    await expect(soldOut.first()).toBeVisible({ timeout: 150_000 })
  })
  const token = await accessToken(page)
  const seats = await seatMap(sessionId)
  // 취소표가 나오면 풀린 좌석을 골라 점유한다. 다른 참가자가 먼저 잡으면 다음 좌석으로 다시 시도한다
  await expect(async () => {
    const st = await seatStatus(token, sessionId)
    const taken = new Set([...st.held, ...st.sold])
    const free = seats.find((s) => !taken.has(s.seatId))
    expect(free).toBeDefined()
    await holdOne(page, free!)
  }).toPass({ timeout: 60_000, intervals: [300] })
  await openCheckout(page)
  await page.getByRole('button', { name: '결제하기' }).click()
  await expect(page.getByRole('heading', { name: '좌석을 확정했어요' })).toBeVisible({ timeout: 60_000 })
})
