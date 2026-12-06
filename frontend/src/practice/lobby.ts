import { ApiError } from '../api/client'
import type { LobbyResponse } from '../api/types'

/** 참가 확인 주기. 서버 participantTtl(30초)보다 충분히 짧다 */
export const HEARTBEAT_MS = 10_000
/** 이 시간 동안 조작이 없으면 참가를 멈춘다 */
export const IDLE_STOP_MS = 5 * 60_000
/** 연속으로 이만큼 실패하면 연결 불안 안내를 띄운다 */
export const HEARTBEAT_FAILS_WARN = 2

/**
 * 서버가 아직 주지 않는 값. 라운드 목록 API에서 응답 필드로 오면 이 객체와 adapt()만 바꾼다.
 * 값은 compose.round.yml의 라운드 시간 프로필(점유 20초, 입장 3분, 결제 시작 최소 잔여 2초)과 같다.
 */
export const ROUND_RULES = {
  seats: 70,
  maxTickets: 4,
  holdSeconds: 20,
  entrySeconds: 180,
  minHoldRemainingSeconds: 2,
} as const

export type LobbyView =
  | { kind: 'ready' } // 대기실 열림, 오픈 전
  | { kind: 'idleServer' } // 열린 라운드 없음, 곧 열림
  | { kind: 'inRound' } // 오픈 이후 → 라운드 화면으로 이동
  | { kind: 'betweenRounds' } // 결과 단계 등, 다음 라운드 대기

export interface LobbyInfo {
  view: LobbyView
  roundId: number | null
  saleOpenAt: number | null
  participants: number
  rules: typeof ROUND_RULES
}

/** 서버 응답을 화면용으로 바꾼다. 응답 필드가 늘면 여기서만 읽는다 */
export function adapt(r: LobbyResponse): LobbyInfo {
  let view: LobbyView
  if (r.idle || r.phase === null) view = { kind: 'idleServer' }
  else if (r.phase === 'WAITING') view = { kind: 'ready' }
  else if (r.phase === 'OPEN' || r.phase === 'SOLD_OUT' || r.phase === 'RELEASE') view = { kind: 'inRound' }
  else view = { kind: 'betweenRounds' }
  return {
    view,
    roundId: r.roundId,
    saleOpenAt: r.saleOpenAt ? Date.parse(r.saleOpenAt) : null,
    participants: r.participants,
    rules: ROUND_RULES,
  }
}

/** 응답 Date 헤더로 서버 시계와의 차이를 구한다(ms, 서버 - 로컬). 헤더가 없으면 이전 값 유지 */
export function clockOffset(headers: Headers, localNow: number, prev = 0): number {
  const d = headers.get('Date')
  const t = d ? Date.parse(d) : NaN
  return Number.isNaN(t) ? prev : t - localNow
}

/** 오픈까지 남은 ms. 서버 시각 기준이며 0 밑으로 내려가지 않는다 */
export function remainingMs(saleOpenAt: number, localNow: number, offset: number): number {
  return Math.max(0, saleOpenAt - (localNow + offset))
}

export function formatCountdown(ms: number): string {
  const total = Math.ceil(ms / 1000)
  const m = Math.floor(total / 60)
  const s = total % 60
  return `${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`
}

/** 마지막 조작 뒤 IDLE_STOP_MS가 지났는지 */
export function isIdle(lastActivity: number, now: number): boolean {
  return now - lastActivity >= IDLE_STOP_MS
}

export type LobbyError = 'unauthorized' | 'unavailable'

export function lobbyErrorKind(e: unknown): LobbyError {
  if (e instanceof ApiError && e.status === 401) return 'unauthorized'
  return 'unavailable'
}

/** 참가 확인에서 NOT_JOINED(409)면 서버가 참가 기록을 잃은 것이니 다시 참가한다 */
export function needsRejoin(e: unknown): boolean {
  return e instanceof ApiError && e.status === 409
}

/** 초를 화면 문구로. 60초 미만은 초, 그 이상은 분(나머지 초가 있으면 함께) */
export function formatSeconds(sec: number): string {
  if (sec < 60) return `${sec}초`
  const m = Math.floor(sec / 60)
  const r = sec % 60
  return r === 0 ? `${m}분` : `${m}분 ${r}초`
}
