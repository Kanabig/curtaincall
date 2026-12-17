import { ApiError } from '../api/client'
import type { LobbyResponse } from '../api/types'

/** 참가 확인 주기. 서버 participantTtl(30초)보다 충분히 짧다 */
export const HEARTBEAT_MS = 10_000
/** 이 시간 동안 조작이 없으면 참가를 멈춘다 */
export const IDLE_STOP_MS = 5 * 60_000
/** 연속으로 이만큼 실패하면 연결 불안 안내를 띄운다 */
export const HEARTBEAT_FAILS_WARN = 2

export interface Rules {
  seats: number
  maxTickets: number
  holdSeconds: number
  entrySeconds: number
  minHoldRemainingSeconds: number
  /** 점유 없이 활동이 이만큼 없으면 입장 자리를 회수한다. 0이면 회수하지 않는다 */
  idleReclaimSeconds: number
}

/** 서버 규칙을 받기 전(대기실을 거치지 않고 들어온 경우)에 쓰는 값. 라운드 시간 프로필과 같다 */
export const DEFAULT_RULES: Rules = {
  seats: 70,
  maxTickets: 4,
  holdSeconds: 20,
  entrySeconds: 180,
  minHoldRemainingSeconds: 2,
  idleReclaimSeconds: 60,
}

const RULES_KEY = 'practice.rules'
let rulesCache: Rules | null = null

/** 대기실 응답의 규칙을 탭 단위로 기억한다. 좌석·결제 화면이 같은 값을 쓴다 */
export function saveRules(rules: Rules) {
  rulesCache = rules
  try {
    sessionStorage.setItem(RULES_KEY, JSON.stringify(rules))
  } catch {
    // 저장소를 못 쓰면 이 탭의 메모리 값만 쓴다
  }
}

export function currentRules(): Rules {
  if (rulesCache) return rulesCache
  try {
    const raw = sessionStorage.getItem(RULES_KEY)
    if (raw) {
      rulesCache = { ...DEFAULT_RULES, ...(JSON.parse(raw) as Partial<Rules>) }
      return rulesCache
    }
  } catch {
    // 깨진 값은 무시하고 기본값을 쓴다
  }
  return DEFAULT_RULES
}

const ROUND_KEY = 'practice.round'

/** 화면 머리글에 쓰는 라운드 정보. 대기실 응답에서 회차가 정해지면 기억한다 */
interface RoundInfo {
  sessionId: number
  roundId: number
  scale: LobbyResponse['scale']
}

let roundCache: RoundInfo | null = null

export function saveRound(r: Pick<LobbyResponse, 'sessionId' | 'roundId' | 'scale'>) {
  if (r.sessionId == null || r.roundId == null) return
  roundCache = { sessionId: r.sessionId, roundId: r.roundId, scale: r.scale }
  try {
    sessionStorage.setItem(ROUND_KEY, JSON.stringify(roundCache))
  } catch {
    // 저장소를 못 쓰면 이 탭의 메모리 값만 쓴다
  }
}

function savedRound(): RoundInfo | null {
  if (roundCache) return roundCache
  try {
    const raw = sessionStorage.getItem(ROUND_KEY)
    return raw ? (JSON.parse(raw) as RoundInfo) : null
  } catch {
    return null
  }
}

const SCALE_NAMES: Record<LobbyResponse['scale'], string> = { SMALL: '소형' }

/** "소형 라운드 #12". 대기실을 거치지 않았거나 다른 회차면 번호 없이 */
export function roundTitle(sessionId: string | number): string {
  const r = savedRound()
  return r && String(r.sessionId) === String(sessionId) ? `${SCALE_NAMES[r.scale]} 라운드 #${r.roundId}` : '연습 라운드'
}

export type LobbyView =
  | { kind: 'ready' } // 대기실 열림, 오픈 전
  | { kind: 'idleServer' } // 열린 라운드 없음, 곧 열림
  | { kind: 'inRound' } // 오픈 이후 → 라운드 화면으로 이동
  | { kind: 'betweenRounds' } // 결과 단계 등, 다음 라운드 대기

export interface LobbyInfo {
  view: LobbyView
  roundId: number | null
  saleOpenAt: number | null
  sessionId: number | null
  participants: number
  bots: number
  rules: Rules
  /** 서버 시계 - 로컬 시계(ms). 응답을 받은 시각 기준 */
  clockOffset: number
}

/** 대기열에서 대기실로 돌아올 때 history state로 넘긴다. 새로고침해도 남는다 */
export interface LobbyState {
  /** 입장할 수 없다고 확인된 회차. 이 회차의 대기열로는 다시 보내지 않는다 */
  blockedSessionId?: string
}

/** 서버 응답을 화면용으로 바꾼다. 응답 필드가 늘면 여기서만 읽는다 */
export function adapt(r: LobbyResponse, localNow = Date.now(), blockedSessionId?: string): LobbyInfo {
  let view: LobbyView
  if (r.idle || r.phase === null) view = { kind: 'idleServer' }
  else if (r.phase === 'WAITING') view = { kind: 'ready' }
  else if ((r.phase === 'OPEN' || r.phase === 'SOLD_OUT' || r.phase === 'RELEASE') && String(r.sessionId) !== blockedSessionId) view = { kind: 'inRound' }
  else view = { kind: 'betweenRounds' }
  return {
    view,
    roundId: r.roundId,
    saleOpenAt: r.saleOpenAt ? Date.parse(r.saleOpenAt) : null,
    sessionId: r.sessionId,
    participants: r.participants,
    bots: r.bots,
    rules: {
      seats: r.rules.seats,
      maxTickets: r.rules.maxTickets,
      holdSeconds: r.rules.holdTtlSeconds,
      entrySeconds: r.rules.entryTtlSeconds,
      minHoldRemainingSeconds: r.rules.minHoldRemainingSeconds,
      idleReclaimSeconds: r.rules.idleReclaimSeconds,
    },
    clockOffset: serverOffset(r.serverTime, localNow),
  }
}

/** 응답의 serverTime으로 서버 시계와의 차이를 구한다(ms, 서버 - 로컬). 읽을 수 없으면 0 */
export function serverOffset(serverTime: string | null | undefined, localNow: number): number {
  const t = serverTime ? Date.parse(serverTime) : NaN
  return Number.isNaN(t) ? 0 : t - localNow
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
