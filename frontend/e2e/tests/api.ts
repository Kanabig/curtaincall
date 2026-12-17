// 시험 준비와 경쟁 참가자 역할용 API 호출. 화면으로 보는 흐름은 여기서 하지 않는다.
const base = process.env.BASE_URL ?? 'http://localhost:5173'

export async function call(method: string, path: string, token?: string, body?: unknown, headers: Record<string, string> = {}) {
  const res = await fetch(`${base}/api/v1${path}`, {
    method,
    headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: `Bearer ${token}` } : {}), ...headers },
    body: body === undefined ? undefined : JSON.stringify(body),
  })
  const text = await res.text()
  return { status: res.status, json: text ? JSON.parse(text) : null }
}

export const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms))

export async function guestToken(nickname: string): Promise<string> {
  const r = await call('POST', '/auth/guest', undefined, { nickname })
  if (r.status !== 200 && r.status !== 201) throw new Error(`게스트 발급 실패: ${r.status} ${JSON.stringify(r.json)}`)
  return r.json.accessToken
}

/** 소형 라운드가 오픈~취소표 구간에 있는지. */
export async function smallRoundRunning(): Promise<boolean> {
  const r = await call('GET', '/rounds')
  if (r.status !== 200) throw new Error(`라운드 조회 실패: ${r.status}`)
  return r.json.rounds.some((x: { scale: string; phase: string }) => x.scale === 'SMALL' && x.phase === 'RUNNING')
}

export interface SeatRow { seatId: number; floor: number; section: string; x: number; y: number }

export async function seatMap(sessionId: number | string): Promise<SeatRow[]> {
  const r = await call('GET', `/sessions/${sessionId}/seat-map`)
  return r.json ?? []
}

export async function seatStatus(token: string, sessionId: number | string): Promise<{ held: number[]; sold: number[] }> {
  const r = await call('GET', `/sessions/${sessionId}/seat-status`, token)
  // 닫힌 회차의 오류 응답에는 좌석 목록이 없다
  return r.status === 200 ? r.json : { held: [], sold: [] }
}

/** 대기열에 들어가 입장 토큰을 받을 때까지 기다린다. 경쟁 참가자 역할이다. */
export async function admit(token: string, sessionId: number | string, timeoutMs = 60_000): Promise<string> {
  const deadline = Date.now() + timeoutMs
  let r = await call('POST', `/queue/sessions/${sessionId}/entries`, token)
  while (Date.now() < deadline) {
    if (r.json?.status === 'ADMITTED') return r.json.entryToken
    await sleep(Math.min(r.json?.pollAfterMs ?? 1000, 1000))
    r = await call('GET', `/queue/sessions/${sessionId}/entries/me`, token)
  }
  throw new Error(`입장 대기 시간 초과: ${JSON.stringify(r.json)}`)
}

/** 좌석을 점유한다. 이미 잡힌 좌석이면 false. */
export async function tryHold(token: string, sessionId: number | string, entryToken: string, seatId: number): Promise<boolean> {
  const r = await call('POST', `/sessions/${sessionId}/holds`, token, { seatIds: [seatId] }, { 'X-Entry-Token': entryToken })
  return r.status === 201 || r.status === 200
}

const pgBase = process.env.MOCK_PG_URL ?? 'http://localhost:8090'

/** 가짜 PG의 승인 지연을 바꾼다. null이면 설정을 기본값으로 되돌린다. */
export async function setPgDelay(ms: number | null): Promise<void> {
  const res =
    ms === null
      ? await fetch(`${pgBase}/pg/admin/faults`, { method: 'DELETE' })
      : await fetch(`${pgBase}/pg/admin/faults`, {
          method: 'PUT',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ delayMs: ms, failureRate: 0, timeoutRate: 0, dropResponseRate: 0 }),
        })
  if (!res.ok) throw new Error(`가짜 PG 설정 실패: ${res.status} (MOCK_PG_URL=${pgBase})`)
}
