// 점유·입장 만료는 서버 시계로 정해진다. 브라우저 시계가 어긋나도 맞게 보이도록 응답의 Date 헤더로 시차를 구한다.
const KEY = 'curtaincall.clockOffset'

/** 시차(서버 - 브라우저, ms)가 있을 수 있는 범위. 표본이 쌓일수록 좁아진다 */
let bounds: { low: number; high: number } | null = null
let offset: number | null = null

function savedOffset(): number {
  try {
    return Number(sessionStorage.getItem(KEY)) || 0
  } catch {
    return 0
  }
}

/** 새로고침 직후 응답을 받기 전에도 보관한 시차를 쓴다 */
export function serverNow(): number {
  offset ??= savedOffset()
  return Date.now() + offset
}

/** 캐시할 수 있는 응답은 Date가 저장 시점의 값일 수 있다 */
function cacheable(headers: Headers): boolean {
  const control = headers.get('Cache-Control') ?? ''
  return headers.has('Age') || /(^|,)\s*(public|immutable|max-age=[1-9])/i.test(control)
}

export function sampleServerDate(headers: Headers, sentAt: number, receivedAt: number) {
  const date = Date.parse(headers.get('Date') ?? '')
  if (Number.isNaN(date) || cacheable(headers)) return
  // Date는 초 아래를 버린 값이고 요청을 보낸 뒤 받기 전 사이에 찍힌다
  const low = date - receivedAt
  const high = date + 1000 - sentAt
  // 앞의 범위와 겹치지 않으면 브라우저 시계가 바뀐 것이라 새로 잡는다
  bounds = bounds && low <= bounds.high && high >= bounds.low ? { low: Math.max(low, bounds.low), high: Math.min(high, bounds.high) } : { low, high }
  offset = Math.round((bounds.low + bounds.high) / 2)
  try {
    sessionStorage.setItem(KEY, String(offset))
  } catch {
    // 저장소를 못 쓰면 이 탭의 메모리 값만 쓴다
  }
}

/** 테스트용 */
export function resetServerClock() {
  bounds = null
  offset = null
}
