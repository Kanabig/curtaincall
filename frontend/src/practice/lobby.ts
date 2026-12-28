import { ApiError } from '../api/client'
import type { LobbyResponse, RoundScale } from '../api/types'
import { SCALE_NAMES, loadScale, parseScale } from './roundScale'

/** 참가 확인 주기. 서버 participantTtl(30초)보다 충분히 짧다 */
export const HEARTBEAT_MS = 10_000
/** 다시 들어갈 회차가 매진·취소표 단계일 때의 확인 주기. 취소표 구간(20초)이 짧아 버튼이 늦게 열리지 않게 한다 */
export const REJOIN_HEARTBEAT_MS = 3_000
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

const ROUNDS_KEY = 'practice.rounds'

/** 회차별 라운드 번호와 크기. 다른 크기의 대기실을 다녀와도 앞 회차의 머리글과 종료 판정이 바뀌지 않게 회차마다 남긴다 */
type RoundInfos = Record<string, { roundId: number; scale: RoundScale }>

let roundsCache: RoundInfos | null = null

function savedRounds(): RoundInfos {
  if (roundsCache) return roundsCache
  try {
    return (JSON.parse(sessionStorage.getItem(ROUNDS_KEY) ?? 'null') as RoundInfos | null) ?? {}
  } catch {
    return {}
  }
}

export function saveRound(r: Pick<LobbyResponse, 'sessionId' | 'roundId' | 'scale'>) {
  if (r.sessionId == null || r.roundId == null) return
  roundsCache = { ...savedRounds(), [r.sessionId]: { roundId: r.roundId, scale: r.scale } }
  try {
    sessionStorage.setItem(ROUNDS_KEY, JSON.stringify(roundsCache))
  } catch {
    // 저장소를 못 쓰면 이 탭의 메모리 값만 쓴다
  }
}

/** 회차의 라운드 크기. 대기실을 거치지 않은 회차는 고른 크기로 본다 */
export function sessionScale(sessionId: string | number): RoundScale {
  const r = savedRounds()[String(sessionId)]
  return r ? parseScale(r.scale) : loadScale()
}

/** "소형 라운드 #12". 대기실을 거치지 않은 회차면 번호 없이 */
export function roundTitle(sessionId: string | number): string {
  const r = savedRounds()[String(sessionId)]
  return r ? `${SCALE_NAMES[parseScale(r.scale)]} 라운드 #${r.roundId}` : '연습 라운드'
}

export type RejoinPhase = 'OPEN' | 'SOLD_OUT' | 'RELEASE'

export type LobbyView =
  | { kind: 'ready' } // 대기실 열림, 오픈 전
  | { kind: 'idleServer' } // 열린 라운드 없음, 곧 열림
  | { kind: 'inRound' } // 오픈 이후 → 라운드 화면으로 이동
  | { kind: 'rejoin'; phase: RejoinPhase } // 대기열에서 돌아온 회차가 아직 진행 중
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
  /** 대기를 취소했거나 입장할 수 없었던 회차. 이 회차의 대기열로는 자동으로 보내지 않는다 */
  blockedSessionId?: string
}

/** 대기실에서 대기열로 넘어갈 때의 history state. 새로고침해도 남는다 */
export interface QueueEntryState {
  /** 취소표 버튼으로 들어왔다. 아직 매진이면 좌석이 풀릴 때까지 진입을 다시 시도한다 */
  releaseWait?: boolean
}

/** 서버 응답을 화면용으로 바꾼다. 응답 필드가 늘면 여기서만 읽는다 */
export function adapt(r: LobbyResponse, localNow = Date.now(), blockedSessionId?: string): LobbyInfo {
  let view: LobbyView
  if (r.idle || r.phase === null) view = { kind: 'idleServer' }
  else if (r.phase === 'WAITING') view = { kind: 'ready' }
  else if (r.phase === 'OPEN' || r.phase === 'SOLD_OUT' || r.phase === 'RELEASE') {
    view = String(r.sessionId) === blockedSessionId ? { kind: 'rejoin', phase: r.phase } : { kind: 'inRound' }
  }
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

export function heartbeatMs(view: LobbyView | undefined): number {
  return view?.kind === 'rejoin' && view.phase !== 'OPEN' ? REJOIN_HEARTBEAT_MS : HEARTBEAT_MS
}

/** 오픈 시각이 지났는데 아직 전이 전일 때의 확인 주기 */
const OPENING_HEARTBEAT_MS = 1000

/** 다음 참가 확인까지의 간격. 오픈 전이면 오픈 시각에 맞춰 확인한다 */
export function lobbyDelay(info: LobbyInfo | null, now: number): number {
  const period = heartbeatMs(info?.view)
  if (info?.view.kind !== 'ready' || info.saleOpenAt == null) return period
  const left = remainingMs(info.saleOpenAt, now, info.clockOffset)
  return left > 0 ? Math.min(period, left) : OPENING_HEARTBEAT_MS
}

/** 다시 들어갈 수 있는 회차의 대기실 문구. canEnter가 false면 버튼을 누를 수 없다 */
export function rejoinCopy(phase: RejoinPhase): { title: string; big: string; desc: string; button: string; canEnter: boolean } {
  const auto = '누르지 않으면 다음 라운드에 자동으로 참가해요.'
  switch (phase) {
    case 'OPEN':
      return {
        title: '이번 라운드가 진행 중이에요',
        big: '진행 중',
        desc: `다시 들어가면 대기열 맨 뒤에서 기다려요.\n${auto}`,
        button: '이번 라운드에 다시 들어가기',
        canEnter: true,
      }
    case 'SOLD_OUT':
      return {
        title: '지금은 매진이에요',
        big: '매진',
        desc: `취소표 구간이 되면 다시 들어갈 수 있어요.\n${auto}`,
        button: '다음 라운드를 기다려요',
        canEnter: false,
      }
    case 'RELEASE':
      return {
        title: '취소표 구간이에요',
        big: '취소표',
        desc: `아직 풀린 좌석이 없으면 나올 때까지 기다려요.\n${auto}`,
        button: '취소표 잡으러 가기',
        canEnter: true,
      }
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
