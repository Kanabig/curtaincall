import { expect, test, type Locator, type Page } from '@playwright/test'
import { adminToken, createSession, ensurePerformance, seatMap } from './api'

const CELL = 14
const PASSWORD = 'password-1234'

let perf: { id: number; name: string }
let sessionId: number

test.beforeAll(async () => {
  const admin = await adminToken()
  perf = await ensurePerformance(admin)
  // 판매 오픈이 곧 되는 회차. 대기열 진입 화면의 오픈 전 카운트다운도 함께 지난다
  sessionId = await createSession(admin, perf.id, 8)
})

async function logout(page: Page) {
  await page.getByRole('link', { name: 'MY', exact: true }).click()
  await page.getByRole('button', { name: '로그아웃' }).click()
  await expect(page.getByLabel('주 메뉴').getByRole('link', { name: '로그인' })).toBeVisible()
}

/** 달력에서 날짜를 고르고 시간을 입력한다. value는 'YYYY-MM-DDTHH:mm'. */
async function pickDateTime(page: Page, form: Locator, label: string, value: string) {
  const [date, time] = value.split('T')
  const [y, m, d] = date.split('-').map(Number)
  await form.getByRole('button', { name: new RegExp(`^${label} 날짜`) }).click()
  const calendar = form.getByRole('dialog', { name: `${label} 날짜 고르기` })
  while (!(await calendar.getByText(`${y}년 ${m}월`, { exact: true }).isVisible())) {
    await calendar.getByRole('button', { name: '다음 달' }).click()
  }
  await calendar.getByRole('button', { name: new RegExp(`^${y}년 ${m}월 ${d}일 `) }).click()
  await form.getByLabel(`${label} 시간`).fill(time)
}

// 화면 입력용 KST 시각(YYYY-MM-DDTHH:mm)
function kst(offsetMs: number): string {
  const p = new Intl.DateTimeFormat('sv-SE', {
    timeZone: 'Asia/Seoul', year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hour12: false,
  }).format(new Date(Date.now() + offsetMs))
  return p.replace(' ', 'T')
}

test('가입부터 결제, 예매 내역 취소까지', async ({ page }) => {
  const email = `e2e-${Date.now()}@example.com`

  await test.step('가입하면 로그인 상태가 되고 관리 메뉴는 보이지 않는다', async () => {
    await page.goto('/signup')
    await page.getByLabel('이메일').fill(email)
    await page.getByLabel(/^비밀번호/).fill(PASSWORD)
    await page.getByLabel('이름').fill('e2e')
    await page.getByRole('button', { name: '가입하기' }).click()
    // 모바일은 하단 메뉴에 MY가 로그인 전에도 보이므로, 가입·로그인 요청이 끝나 화면이 넘어간 것으로 확인한다
    await expect(page).not.toHaveURL(/\/signup$/)
    await expect(page.getByRole('link', { name: '예매내역' })).toBeVisible()
    await expect(page.getByRole('link', { name: '관리', exact: true })).toHaveCount(0)
  })

  await test.step('관리 주소로 직접 들어가도 관리 화면이 열리지 않는다', async () => {
    await page.goto('/admin')
    await expect(page).toHaveURL(/\/$/)
    await expect(page.getByRole('heading', { name: '회차 관리' })).toHaveCount(0)
  })

  await test.step('로그아웃 뒤 다시 로그인한다', async () => {
    await page.goto('/')
    await logout(page)
    await page.getByRole('link', { name: '로그인' }).click()
    await page.getByLabel('이메일').fill(email)
    await page.getByLabel('비밀번호').fill(PASSWORD)
    await page.getByRole('button', { name: '로그인' }).click()
    await expect(page).not.toHaveURL(/\/login$/)
  })

  await test.step('공연을 검색해 상세로 들어가고 회차의 대기열로 간다', async () => {
    await page.goto(`/performances?keyword=${encodeURIComponent(perf.name)}`)
    await page.getByRole('link', { name: new RegExp(perf.name.slice(0, 10)) }).first().click()
    await expect(page.getByRole('heading', { name: perf.name })).toBeVisible()
    // 이전 실행이 남긴 회차가 있으면 기본 선택 날짜에 시험 회차가 없을 수 있어, 링크가 보일 때까지 날짜를 넘겨 본다
    const link = page.locator(`a[href="/sessions/${sessionId}/queue"]`)
    const chips = page.getByRole('group', { name: '공연 날짜' }).getByRole('button')
    for (let i = 0, n = await chips.count(); i < n && !(await link.isVisible()); i++) await chips.nth(i).click()
    await link.click()
  })

  await test.step('오픈 전에는 카운트다운, 오픈되면 자동으로 입장해 좌석 화면이 열린다', async () => {
    await expect(page).toHaveURL(new RegExp(`/sessions/${sessionId}/seats$`), { timeout: 60_000 })
    await expect(page.getByRole('heading', { name: '좌석 선택' })).toBeVisible()
    await expect(page.getByLabel('좌석 배치도')).toBeVisible()
  })

  await test.step('좌석을 고르고 점유한다', async () => {
    // 좌석 재고는 비동기로 만들어지므로 점유가 되기까지 선택·점유를 반복한다
    const seats = await seatMap(sessionId)
    expect(seats.length).toBeGreaterThan(0)
    const s = seats[0]
    // 구역이 여럿이면 그 좌석이 있는 구역을 먼저 고른다
    const sectionButton = page.getByRole('button', { name: new RegExp(`^${s.floor}층 ${s.section}구역`) })
    if (await sectionButton.count()) await sectionButton.click()
    const canvas = page.getByLabel('좌석 배치도')
    await expect(canvas).toBeVisible()
    const attr = async (name: string) => Number(await canvas.getAttribute(name))
    await expect(async () => {
      if (!(await page.getByText(/점유한 좌석 1석/).isVisible())) {
        const box = (await canvas.boundingBox())!
        const k = box.width / (await attr('data-content-w'))
        const x = ((await attr('data-gutter')) + (s.x - (await attr('data-origin-x'))) * CELL + CELL / 2) * k
        const y = ((s.y - (await attr('data-origin-y'))) * CELL + CELL / 2) * k
        await canvas.click({ position: { x, y } })
        await expect(page.getByText(/선택 1석/)).toBeVisible({ timeout: 2000 })
        await page.getByRole('button', { name: '1석 선택 완료' }).click()
      }
      await expect(page.getByText(/점유한 좌석 1석/)).toBeVisible({ timeout: 5000 })
    }).toPass({ timeout: 90_000 })
  })

  await test.step('결제하면 예매가 확정된다', async () => {
    await page.getByRole('button', { name: '결제하기' }).click()
    await expect(page.getByRole('heading', { name: '주문 확인' })).toBeVisible()
    await expect(page.getByRole('button', { name: '결제하기' })).toBeEnabled()
    await page.getByRole('button', { name: '결제하기' }).click()
    await expect(page.getByRole('heading', { name: '예매가 완료되었어요' })).toBeVisible({ timeout: 60_000 })
  })

  await test.step('예매 내역에서 취소하면 환불되고 취소됨으로 바뀐다', async () => {
    await page.getByRole('link', { name: '예매 내역 보기' }).click()
    await page.locator('.res-table a').first().click()
    await page.getByRole('button', { name: '예매 취소' }).click()
    await page.getByRole('alertdialog', { name: '예매를 취소할까요?' }).getByRole('button', { name: '예매 취소' }).click()
    await expect(page.getByText(/취소되었고 결제 금액 .*환불되었어요/)).toBeVisible({ timeout: 60_000 })
    await page.getByRole('link', { name: '← 예매 내역' }).click()
    await page.getByRole('tab', { name: /^지난·취소/ }).click()
    await expect(page.locator('.res-table').getByText('취소·환불 완료')).toBeVisible()
  })
})

test('홈에서 장르로 들어가 조건을 고르고 지운다', async ({ page }) => {
  await page.goto('/')
  await expect(page.getByRole('heading', { name: '곧 열리는 판매' })).toBeVisible()
  await page.getByRole('navigation', { name: '장르 바로가기' }).getByRole('link', { name: '뮤지컬' }).click()
  const applied = page.getByRole('group', { name: '적용된 조건' })
  await expect(applied.getByRole('button', { name: '뮤지컬 조건 지우기' })).toBeVisible()

  await page.getByRole('button', { name: '지역', exact: true }).click()
  await page.getByRole('group', { name: '지역 고르기' }).getByRole('button', { name: '제주' }).click()
  await page.getByRole('group', { name: '뮤지컬 하위 분류' }).getByRole('button', { name: '내한' }).click()
  await expect(page.getByText('검색된 결과가 없어요.')).toBeVisible()
  await applied.getByRole('button', { name: '내한 조건 지우기' }).click()
  await expect(applied.getByRole('button', { name: '내한 조건 지우기' })).toHaveCount(0)
  await expect(applied.getByRole('button', { name: '제주 조건 지우기' })).toBeVisible()

  await page.getByRole('button', { name: /^정렬/ }).click()
  await page.getByRole('group', { name: '정렬 고르기' }).getByRole('button', { name: '종료 임박순' }).click()
  await expect(page).toHaveURL(/sort=END/)
  // 결과가 있으면 '모두 지우기', 없으면 '조건 모두 지우기'
  await page.getByRole('button', { name: /모두 지우기$/ }).click()
  await expect(applied.getByRole('button')).toHaveCount(0)
  await expect(page).toHaveURL(/\/performances\?sort=END$/)
})

test('관리자는 관리 메뉴로 회차를 등록한다', async ({ page }) => {
  await page.goto('/login')
  await page.getByLabel('이메일').fill(process.env.ADMIN_EMAIL ?? 'admin@curtaincall.local')
  await page.getByLabel('비밀번호').fill(process.env.ADMIN_PASSWORD ?? 'admin-local-password')
  await page.getByRole('button', { name: '로그인' }).click()
  await page.getByRole('link', { name: '관리', exact: true }).click()
  await expect(page.getByRole('heading', { name: '관리', exact: true })).toBeVisible()

  await page.getByRole('link', { name: '회차 관리', exact: true }).click()
  await page.getByLabel('판매 공연').selectOption(String(perf.id))
  const form = page.getByRole('complementary', { name: '회차 추가' })
  await expect(form).toBeVisible()
  const rows = page.locator('.session-table tbody tr')
  const before = await rows.count()

  // 시각은 KST 기준. 오픈은 사흘 뒤, 공연은 닷새 뒤라 다른 시험과 겹치지 않는다
  await pickDateTime(page, form, '공연 일시', kst(5 * 86400_000))
  await pickDateTime(page, form, '판매 오픈', kst(3 * 86400_000))
  await form.getByRole('button', { name: '회차 등록' }).click()
  await expect(page.getByText('회차를 등록했습니다.')).toBeVisible()
  await expect(rows).toHaveCount(before + 1)
})
