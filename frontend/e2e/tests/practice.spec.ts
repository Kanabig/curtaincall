import { expect, test, type Page } from '@playwright/test'
import { admit, guestToken, seatMap, seatStatus, setPgDelay, sleep, smallRoundRunning, tryHold, type SeatRow } from './api'

// 라운드 엔진이 고정 주기로 돌고 있는 compose 위에서 돌린다(대기실 → 오픈 → 매진 → 취소표 → 결과).
// 봇이 0명이면 라운드가 오픈 직후 끝나 사람이 들어갈 시간이 없다. 취소 봇(30%)이 하나도 없으면 봇이 일찍 끝나 오픈 구간이 짧아지므로
// ROUND_BOTS=10 스택에서 돈다. 좌석은 그때그때 비어 있는 것을 고른다. 취소표 시험만 매진이 나야 해서 봇 50, 취소표 구간 60초 스택(E2E_BOTS=1)에서 돈다.
const WITH_BOTS = process.env.E2E_BOTS === '1'
const CELL = 14
const ROUND_WAIT = 240_000
// 환불 시험용. 점유 TTL(기본 20초)보다 긴 승인 지연을 가짜 PG에 건다
const HOLD_TTL_MS = Number(process.env.E2E_HOLD_TTL_MS ?? 20_000)
const PG_DELAY_MS = Number(process.env.E2E_PG_DELAY_MS ?? HOLD_TTL_MS + 8_000)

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
  // 이미 열린 라운드가 있으면 대기실을 거치지 않고 바로 대기열로 넘어갈 수 있다
  await expect(page).toHaveURL(/\/(lobby|queue\/\d+|sessions\/\d+\/seats)$/)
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

/**
 * 비어 있는 좌석을 골라 점유할 때까지 빠르게 시도하고, 점유한 좌석을 돌려준다.
 * 다른 참가자가 먼저 잡으면 화면이 선택을 지우므로 곧바로 다른 좌석으로 다시 한다.
 * 시간이 다 됐거나 gaveUp이 참이 되면 null.
 */
async function tryHoldFree(
  page: Page,
  sessionId: number,
  seats: SeatRow[],
  timeoutMs: number,
  gaveUp: () => Promise<boolean> = async () => false,
): Promise<SeatRow | null> {
  await expect(page.getByRole('heading', { name: '좌석 선택' })).toBeVisible()
  const token = await accessToken(page)
  const done = page.getByRole('button', { name: '1석 선택 완료' })
  const held = page.getByText(/점유한 좌석 1석/)
  const cleared = page.getByRole('button', { name: '좌석을 골라 주세요' })
  const deadline = Date.now() + timeoutMs
  let tried: SeatRow | null = null
  while (Date.now() < deadline) {
    // 점유 응답이 늦게 온 경우
    if (tried && (await held.isVisible())) return tried
    if (await gaveUp()) return null
    const st = await seatStatus(token, sessionId)
    const taken = new Set([...st.held, ...st.sold])
    const free = seats.filter((x) => !taken.has(x.seatId))
    if (free.length === 0) {
      await sleep(300)
      continue
    }
    const s = free[Math.floor(Math.random() * free.length)]
    try {
      await clickSeat(page, s)
    } catch (e) {
      // 누르는 사이에 화면이 넘어갔으면 놓친 것이고, 아니면 화면 오류다
      if (await gaveUp()) return null
      throw e
    }
    // 화면의 좌석 상태가 아직 옛것이면 선택되지 않고, 누르기 직전에 선택이 지워질 수도 있다
    if (!(await done.waitFor({ timeout: 500 }).then(() => true, () => false))) continue
    if (!(await done.click({ timeout: 500 }).then(() => true, () => false))) continue
    tried = s
    // 성공하면 점유 안내가, 다른 참가자가 먼저 잡았으면 빈 선택이 나온다
    await held.or(cleared).first().waitFor({ timeout: 3000 }).catch(() => undefined)
    if (await held.isVisible()) return s
  }
  return null
}

async function holdFree(page: Page, sessionId: number, seats: SeatRow[], timeoutMs: number): Promise<SeatRow> {
  const seat = await tryHoldFree(page, sessionId, seats, timeoutMs)
  if (!seat) throw new Error('시간 안에 좌석을 점유하지 못했다')
  return seat
}

async function openCheckout(page: Page) {
  await page.getByRole('button', { name: '결제하기' }).click()
  await expect(page.getByRole('heading', { name: '주문 확인' })).toBeVisible()
  await expect(page.getByRole('button', { name: '결제하기' })).toBeEnabled({ timeout: 15_000 })
}

/** 결과 화면에 기대한 제목이 뜰 때까지(라운드가 결과 구간에 들어갈 때까지) 다시 확인을 누른다. */
async function expectResult(page: Page, headline: RegExp | string) {
  await page.goto('/result')
  await expect(async () => {
    const target = page.getByRole('heading', { name: headline })
    if (!(await target.isVisible())) {
      const retry = page.getByRole('button', { name: '다시 확인' })
      if (await retry.isVisible()) await retry.click()
      await expect(target).toBeVisible({ timeout: 4000 })
    }
  }).toPass({ timeout: ROUND_WAIT, intervals: [2000] })
}

test('입구부터 결제, 결과까지 한 라운드를 끝낸다', async ({ page }) => {
  test.skip(WITH_BOTS, '취소 봇 스택은 좌석 경쟁이 심해 확정 시험이 흔들린다')
  test.setTimeout(480_000)
  const sessionId = await joinRound(page, nick('ok'))

  await test.step('대기열을 지나 좌석 화면이 열린다', async () => {
    await expect(page).toHaveURL(new RegExp(`/sessions/${sessionId}/seats$`), { timeout: 60_000 })
  })
  await test.step('좌석을 점유하고 결제하면 확정된다', async () => {
    const seats = await seatMap(sessionId)
    expect(seats.length).toBeGreaterThan(0)
    await holdFree(page, sessionId, seats, 30_000)
    await openCheckout(page)
    await page.getByRole('button', { name: '결제하기' }).click()
    await expect(page.getByRole('heading', { name: '좌석을 확정했어요' })).toBeVisible({ timeout: 60_000 })
  })
  await test.step('라운드가 끝나면 결과에서 성공으로 보인다', async () => {
    await expectResult(page, /결제를 마쳤어요|예매에 성공했어요/)
  })
})

test('결제 승인 중 점유가 끝나 다른 참가자가 좌석을 가져가면 환불된다', async ({ page }) => {
  test.skip(WITH_BOTS, '취소 봇 스택은 환불 시점이 흔들린다')
  test.setTimeout(480_000)
  const sessionId = await joinRound(page, nick('rf'))
  await expect(page).toHaveURL(new RegExp(`/sessions/${sessionId}/seats$`), { timeout: 60_000 })

  // 경쟁 참가자: 입장해 두고, 점유가 끝나는 순간 같은 좌석을 노린다
  const rival = await guestToken(nick('rv'))
  const rivalEntry = await admit(rival, sessionId)
  const seats = await seatMap(sessionId)
  const target = await holdFree(page, sessionId, seats, 30_000)
  await openCheckout(page)
  // 승인이 점유 TTL보다 오래 걸리게 해, 결제를 시작한 뒤 승인 중에 점유가 끝나게 한다. 시험이 끝나면 되돌린다
  await setPgDelay(PG_DELAY_MS)
  try {
    // 가져가는 쪽은 경쟁 참가자일 수도, 봇일 수도 있다. 누가 가져가든 환불로 이어져야 한다
    const rivalLoop = (async () => {
      const deadline = Date.now() + HOLD_TTL_MS + 20_000
      while (Date.now() < deadline) {
        if (await tryHold(rival, sessionId, rivalEntry, target.seatId)) return
        await sleep(200)
      }
    })()
    await page.getByRole('button', { name: '결제하기' }).click()
    await expect(page.getByRole('heading', { name: '좌석을 잃어 환불됐어요' })).toBeVisible({ timeout: 120_000 })
    await rivalLoop
  } finally {
    await setPgDelay(null)
  }

  await expectResult(page, '결제 중 좌석을 놓쳤어요')
})

test('매진된 뒤 나온 취소표를 잡아 결제한다', async ({ page }) => {
  test.skip(!WITH_BOTS, '취소 봇이 있는 스택(E2E_BOTS=1)에서만 돈다')
  // 한 라운드는 길어야 4분쯤(대기실 30초, 오픈 120초, 매진 5초, 취소표 60초, 결과 20초)이고, 첫 참가는 앞 라운드가 끝나기를 3분쯤 더 기다린다
  test.setTimeout(1_200_000)

  const failures: string[] = []
  page.on('pageerror', (e) => failures.push(`화면 오류: ${e.message}`))
  page.on('response', (r) => {
    if (r.url().includes('/api/') && r.status() >= 500) failures.push(`${r.status()} ${r.url()}`)
  })
  const over = page.getByRole('status').filter({ hasText: '라운드가 끝났어요' }).first()

  // 봇이 좌석을 남긴 채 라운드가 끝나거나, 취소표를 봇이 먼저 다 가져가기도 한다. 그러면 다음 라운드에 다시 참가한다.
  // 좌석을 잡은 뒤의 실패, 화면 오류, 5xx는 다시 하지 않는다.
  // 매진 중 회수 시간보다 오래 가만히 있어도 자리가 남는지는 queue 테스트(SoldOutTests)가 본다
  let caught = false
  for (let round = 1; round <= 3 && !caught; round++) {
    await test.step(`${round}번째 라운드`, async () => {
      // 진행 중인 라운드에 합류하면 좌석 화면이 뜨기 전에 끝날 수 있어, 끝난 뒤 다음 라운드의 대기실부터 참가한다
      await expect.poll(() => smallRoundRunning(), { timeout: 200_000 }).toBe(false)
      const sessionId = await joinRound(page, nick(`tk${round}`))
      const seats = await seatMap(sessionId)
      await expect(page.getByRole('heading', { name: '좌석 선택' })).toBeVisible({ timeout: 60_000 })
      const token = await accessToken(page)
      const entry = await page.evaluate((id) => sessionStorage.getItem(`curtaincall.entry.${id}`), sessionId)
      const entryToken: string = JSON.parse(entry!).token
      // 점유만으로 남은 좌석이 없는 상태는 매진이 아니라 취소표가 나오지 않는다
      const soldOut = page.getByRole('status').filter({ hasText: '매진됐어요' }).first()
      const deadline = Date.now() + 150_000
      while (!(await soldOut.isVisible())) {
        if (await over.isVisible()) {
          console.log(`라운드 ${round}(회차 ${sessionId}): 매진 안 됨`)
          return
        }
        if (Date.now() >= deadline) throw new Error('매진도 라운드 종료도 보이지 않았다')
        // 매진 전 무활동 회수(60초)에 걸리지 않게 점유를 시도하는 사람처럼 활동을 이어 간다.
        // 없는 좌석을 요청해 좌석은 잡지 않는다. gateway는 요청을 넘기기 전에 활동을 기록한다
        await tryHold(token, sessionId, entryToken, 0)
        await soldOut.or(over).first().waitFor({ timeout: 12_000 }).catch(() => undefined)
      }

      // 취소표가 나오면 풀린 좌석을 빠르게 노린다. 봇도 같은 좌석을 다시 가져가므로 시도를 짧게 반복한다.
      // 라운드가 끝나면 좌석 화면에 안내가 뜨거나 대기열로 돌려보내진다
      const ended = async () => !/\/seats$/.test(page.url()) || (await over.isVisible())
      const seat = await tryHoldFree(page, sessionId, seats, 90_000, ended)
      expect(failures).toEqual([])
      if (!seat) {
        console.log(`라운드 ${round}(회차 ${sessionId}): 못 잡음`)
        return
      }
      console.log(`라운드 ${round}(회차 ${sessionId}): 잡음`)
      caught = true
    })
    expect(failures).toEqual([])
  }
  expect(caught, '세 라운드에서 취소표를 잡지 못했다').toBe(true)

  await openCheckout(page)
  await page.getByRole('button', { name: '결제하기' }).click()
  await expect(page.getByRole('heading', { name: '좌석을 확정했어요' })).toBeVisible({ timeout: 60_000 })
  expect(failures).toEqual([])
})
