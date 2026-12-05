import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { PracticeConfig, PracticeResult } from './api/types'
import { PRACTICE_NOTICE, clampSettings, durationLabel, isRunning, practiceStore, resultRows } from './practice'

function memoryStorage() {
  const m = new Map<string, string>()
  return {
    getItem: (k: string) => m.get(k) ?? null,
    setItem: (k: string, v: string) => void m.set(k, v),
    removeItem: (k: string) => void m.delete(k),
  }
}

const config: PracticeConfig = {
  maxBots: 300,
  maxSeats: 500,
  maxCountdownSeconds: 120,
  retentionMinutes: 60,
  defaults: { bots: 100, seats: 200, countdownSeconds: 30, reaction: 'NORMAL' },
}

const result = (over: Partial<PracticeResult> = {}): PracticeResult => ({
  practiceId: 'p-1',
  sessionId: 9120,
  status: 'FINISHED',
  saleOpenAt: '2026-12-05T10:00:00+09:00',
  expiresAt: '2026-12-05T11:00:00+09:00',
  bots: { planned: 300, entered: 300, admitted: 300, finished: 300 },
  holds: { attempts: 812, succeeded: 520, conflicts: 292 },
  orders: { confirmed: 498, failed: 3 },
  soldOut: true,
  soldOutAfterMs: 12_345,
  seatsTotal: 500,
  seatsTakenByBots: 498,
  duplicateSeats: 0,
  ...over,
})

describe('clampSettings', () => {
  it('상한을 넘으면 상한으로, 1 미만이면 1로 줄인다', () => {
    const s = clampSettings({ bots: 9999, seats: 0, countdownSeconds: 121.9, reaction: 'FAST' }, config)
    expect(s).toEqual({ bots: 300, seats: 1, countdownSeconds: 120, reaction: 'FAST' })
  })
  it('숫자가 아닌 값은 1로 둔다', () => {
    expect(clampSettings({ ...config.defaults, bots: Number.NaN }, config).bots).toBe(1)
  })
})

describe('resultRows', () => {
  const value = (rows: ReturnType<typeof resultRows>, label: string) => rows.find((r) => r.label === label)?.value
  it('결과 API 값을 그대로 보여 준다', () => {
    const rows = resultRows(result(), 41)
    expect(value(rows, '내 입장 순번')).toBe('41번째')
    expect(value(rows, '점유 시도')).toBe('812회')
    expect(value(rows, '점유 성공')).toBe('520회')
    expect(value(rows, '점유 충돌')).toBe('292회')
    expect(value(rows, '봇이 잡은 좌석')).toBe('498 / 500석')
    expect(value(rows, '매진까지')).toBe('12.3초')
    expect(value(rows, '초과 판매')).toBe('0건')
  })
  it('대기 없이 입장했거나 매진되지 않았으면 그대로 적는다', () => {
    const rows = resultRows(result({ soldOut: false, soldOutAfterMs: null }), null)
    expect(value(rows, '내 입장 순번')).toBe('대기 없이 입장')
    expect(value(rows, '매진까지')).toBe('매진되지 않음')
  })
  it('초과 판매가 있으면 경고 톤으로 표시한다', () => {
    const row = resultRows(result({ duplicateSeats: 2 }), 1).find((r) => r.label === '초과 판매')
    expect(row).toEqual({ label: '초과 판매', value: '2건', tone: 'danger' })
  })
})

describe('durationLabel', () => {
  it('1분 미만은 초, 이상은 분과 초', () => {
    expect(durationLabel(900)).toBe('0.9초')
    expect(durationLabel(61_000)).toBe('1분 1초')
  })
})

it('진행 중 상태만 폴링 대상이다', () => {
  expect(isRunning(result({ status: 'COUNTDOWN' }))).toBe(true)
  expect(isRunning(result({ status: 'RUNNING' }))).toBe(true)
  expect(isRunning(result({ status: 'FINISHED' }))).toBe(false)
  expect(isRunning(result({ status: 'EXPIRED' }))).toBe(false)
})

it('안내 문구는 실제 API 호출을 명시한다', () => {
  expect(PRACTICE_NOTICE).toContain('브라우저 시뮬레이션이 아니라 실제 예매 API를 호출합니다')
})

describe('practiceStore', () => {
  const rec = { userId: 7, practiceId: 'p-1', sessionId: 9120, performanceId: 3, expiresAt: 10_000 }
  beforeEach(() => vi.stubGlobal('localStorage', memoryStorage()))
  afterEach(() => vi.unstubAllGlobals())

  it('같은 사용자의 만료 전 기록만 돌려준다', () => {
    practiceStore.start(rec)
    expect(practiceStore.current(7, 5_000)?.practiceId).toBe('p-1')
    expect(practiceStore.current(8, 5_000)).toBeNull()
    expect(practiceStore.current(7, 10_000)).toBeNull()
    expect(practiceStore.current(undefined, 5_000)).toBeNull()
  })
  it('회차가 맞을 때만 연습 중으로 본다', () => {
    practiceStore.start(rec)
    expect(practiceStore.forSession(7, '9120', 1)).not.toBeNull()
    expect(practiceStore.forSession(7, 1, 1)).toBeNull()
  })
  it('내 순번은 처음 본 값만 남긴다', () => {
    practiceStore.start(rec)
    practiceStore.recordPosition(9120, 41)
    practiceStore.recordPosition(9120, 3)
    practiceStore.recordPosition(1, 99)
    expect(practiceStore.current(7, 1)?.myPosition).toBe(41)
  })
  it('끝난 연습의 회차도 연습 회차로 기억한다', () => {
    practiceStore.start(rec)
    practiceStore.start({ ...rec, practiceId: 'p-2', sessionId: 9200 })
    practiceStore.clearCurrent()
    expect(practiceStore.current(7, 1)).toBeNull()
    expect(practiceStore.isPracticeSession(9120)).toBe(true)
    expect(practiceStore.isPracticeSession('9200')).toBe(true)
    expect(practiceStore.isPracticeSession(1)).toBe(false)
  })
  it('저장소가 없어도 오류 없이 빈 상태로 동작한다', () => {
    vi.stubGlobal('localStorage', undefined)
    expect(() => practiceStore.start(rec)).not.toThrow()
    expect(practiceStore.current(7, 1)).toBeNull()
  })
})
