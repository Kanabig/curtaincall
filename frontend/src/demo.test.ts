import { describe, expect, it } from 'vitest'
import type { PracticeResult } from './api/types'
import { clamp, durationLabel, resultRows, soldOutText } from './demo'

const base: PracticeResult = {
  practiceId: 'p',
  sessionId: 1,
  status: 'FINISHED',
  saleOpenAt: '2026-12-05T00:00:00Z',
  bots: { planned: 100, entered: 100, admitted: 100, finished: 100 },
  holds: { attempts: 1234, succeeded: 300, conflicts: 934 },
  orders: { confirmed: 280, failed: 20 },
  soldOut: true,
  soldOutAfterMs: 12_345,
  seatsTotal: 300,
  seatsTakenByBots: 300,
  duplicateSeats: 0,
}

describe('demo', () => {
  it('값을 1 이상 상한 이하로 맞춘다', () => {
    expect(clamp(0, 10)).toBe(1)
    expect(clamp(99, 10)).toBe(10)
    expect(clamp(Number.NaN, 10)).toBe(1)
    expect(clamp(3.9, 10)).toBe(3)
  })
  it('시간 표기', () => {
    expect(durationLabel(12_345)).toBe('12.3초')
    expect(durationLabel(61_000)).toBe('1분 1초')
  })
  it('매진 설명: 매진, 진행 중, 미매진', () => {
    expect(soldOutText(base)).toBe('12.3초 만에 매진')
    expect(soldOutText({ ...base, soldOut: false, soldOutAfterMs: null, status: 'RUNNING' })).toBe('아직 매진 전')
    expect(soldOutText({ ...base, soldOut: false, soldOutAfterMs: null, seatsTakenByBots: 120 })).toBe('매진되지 않음 (봇이 끝난 뒤 180석 남음)')
  })
  it('결과 행은 서버 값을 그대로 쓰고 초과 판매는 강조한다', () => {
    const rows = resultRows(base)
    expect(rows.map((r) => r.value)).toEqual(['1,234회', '300회', '934회', '300 / 300석', '12.3초 만에 매진', '0건'])
    expect(resultRows({ ...base, duplicateSeats: 2 }).at(-1)).toEqual({ label: '초과 판매', value: '2건', tone: 'danger' })
  })
})
