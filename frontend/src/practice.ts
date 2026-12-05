// 티켓팅 연습의 화면 쪽 상태. 서버가 주지 않는 것(내 입장 순번, 어떤 회차가 연습이었는지)만 브라우저에 둔다.
import type { PracticeConfig, PracticeReaction, PracticeResult, PracticeSettings } from './api/types'

export const PRACTICE_NOTICE = '이 연습은 브라우저 시뮬레이션이 아니라 실제 예매 API를 호출합니다.'

const KEY = 'curtaincall.practice'
const MAX_SESSIONS = 20

export interface PracticeRecord {
  userId: number
  practiceId: string
  sessionId: number
  performanceId: number
  /** 이 시각이 지나면 서버가 회차를 지운다 */
  expiresAt: number
  /** 대기열에서 처음 본 내 순번. 대기 없이 입장했으면 null */
  myPosition: number | null
}

interface Stored {
  current: PracticeRecord | null
  /** 지난 연습 회차. 내 예매에서 연습 주문을 구분하는 데 쓴다 */
  sessionIds: number[]
}

function read(): Stored {
  try {
    const raw = localStorage.getItem(KEY)
    if (raw) {
      const v = JSON.parse(raw) as Partial<Stored>
      return { current: v.current ?? null, sessionIds: Array.isArray(v.sessionIds) ? v.sessionIds : [] }
    }
  } catch {
    // 저장소를 못 쓰거나 값이 깨졌으면 없는 것으로 본다
  }
  return { current: null, sessionIds: [] }
}

function write(v: Stored) {
  try {
    localStorage.setItem(KEY, JSON.stringify(v))
  } catch {
    // 저장소를 못 쓰면 새로고침 뒤 연습 표시와 내 순번이 사라진다
  }
}

export const practiceStore = {
  start(rec: Omit<PracticeRecord, 'myPosition'>) {
    const prev = read()
    const sessionIds = [rec.sessionId, ...prev.sessionIds.filter((id) => id !== rec.sessionId)].slice(0, MAX_SESSIONS)
    write({ current: { ...rec, myPosition: null }, sessionIds })
  },
  /** 사용자의 연습 기록. 만료됐거나 다른 사용자 것이면 null */
  current(userId: number | undefined, now = Date.now()): PracticeRecord | null {
    const c = read().current
    return c && userId !== undefined && c.userId === userId && c.expiresAt > now ? c : null
  },
  forSession(userId: number | undefined, sessionId: number | string, now = Date.now()): PracticeRecord | null {
    const c = practiceStore.current(userId, now)
    return c && String(c.sessionId) === String(sessionId) ? c : null
  },
  /** 대기열에서 본 첫 순번만 남긴다. 다시 들어가도 덮어쓰지 않는다 */
  recordPosition(sessionId: number | string, position: number) {
    const s = read()
    if (!s.current || String(s.current.sessionId) !== String(sessionId) || s.current.myPosition !== null) return
    write({ ...s, current: { ...s.current, myPosition: position } })
  },
  clearCurrent() {
    write({ ...read(), current: null })
  },
  isPracticeSession(sessionId: number | string): boolean {
    return read().sessionIds.includes(Number(sessionId))
  },
}

/** 서버가 알려 준 상한 안으로 값을 맞춘다. 서버도 같은 값으로 줄이므로 화면과 어긋나지 않게 먼저 맞춘다 */
export function clampSettings(s: PracticeSettings, c: PracticeConfig): PracticeSettings {
  const fit = (v: number, max: number) => Math.min(Math.max(Math.trunc(Number.isFinite(v) ? v : 1), 1), max)
  return { bots: fit(s.bots, c.maxBots), seats: fit(s.seats, c.maxSeats), countdownSeconds: fit(s.countdownSeconds, c.maxCountdownSeconds), reaction: s.reaction }
}

export const REACTION_LABEL: Record<PracticeReaction, string> = {
  SLOW: '느림',
  NORMAL: '보통',
  FAST: '빠름',
}

export const REACTIONS: PracticeReaction[] = ['SLOW', 'NORMAL', 'FAST']

/** 12345 → 12.3초, 61000 → 1분 1초 */
export function durationLabel(ms: number): string {
  if (ms < 60_000) return `${(ms / 1000).toFixed(1)}초`
  const s = Math.round(ms / 1000)
  return `${Math.floor(s / 60)}분 ${s % 60}초`
}

export interface ResultRow {
  label: string
  value: string
  tone?: 'danger'
}

/** 결과 화면 수치. 서버 응답 값을 그대로 옮기고 계산하지 않는다(내 순번은 브라우저가 본 값) */
export function resultRows(r: PracticeResult, myPosition: number | null): ResultRow[] {
  const n = (v: number) => v.toLocaleString('ko-KR')
  return [
    { label: '내 입장 순번', value: myPosition === null ? '대기 없이 입장' : `${n(myPosition)}번째` },
    { label: '점유 시도', value: `${n(r.holds.attempts)}회` },
    { label: '점유 성공', value: `${n(r.holds.succeeded)}회` },
    { label: '점유 충돌', value: `${n(r.holds.conflicts)}회` },
    { label: '봇이 잡은 좌석', value: `${n(r.seatsTakenByBots)} / ${n(r.seatsTotal)}석` },
    { label: '매진까지', value: r.soldOut && r.soldOutAfterMs !== null ? durationLabel(r.soldOutAfterMs) : '매진되지 않음' },
    r.duplicateSeats === 0
      ? { label: '초과 판매', value: '0건' }
      : { label: '초과 판매', value: `${n(r.duplicateSeats)}건`, tone: 'danger' },
  ]
}

export const isRunning = (r: PracticeResult) => r.status === 'COUNTDOWN' || r.status === 'RUNNING'
