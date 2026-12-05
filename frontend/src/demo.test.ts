import { describe, expect, it } from 'vitest'
import type { PracticeResult } from './api/types'
import { RECENT_KEY, addRecent, clamp, durationLabel, loadRecent, removeRecent, resultRows, soldOutText } from './demo'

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

describe('recent demos', () => {
  const memory = () => {
    const m = new Map<string, string>()
    return { getItem: (k: string) => m.get(k) ?? null, setItem: (k: string, v: string) => void m.set(k, v) }
  }
  const item = (i: number) => ({ id: `p${i}`, name: `공연 ${i}`, startedAt: '2026-12-05T00:00:00Z' })

  it('최신순으로 최대 5개만 기억하고 같은 ID는 합친다', () => {
    const s = memory()
    for (let i = 1; i <= 6; i++) addRecent(item(i), s)
    expect(loadRecent(s).map((r) => r.id)).toEqual(['p6', 'p5', 'p4', 'p3', 'p2'])
    expect(addRecent(item(3), s).map((r) => r.id)).toEqual(['p3', 'p6', 'p5', 'p4', 'p2'])
  })

  it('조회되지 않는 시연을 뺀다', () => {
    const s = memory()
    addRecent(item(1), s)
    addRecent(item(2), s)
    expect(removeRecent('p2', s).map((r) => r.id)).toEqual(['p1'])
  })

  it('깨진 값이나 막힌 저장소에서도 동작한다', () => {
    const s = memory()
    s.setItem(RECENT_KEY, '{oops')
    expect(loadRecent(s)).toEqual([])
    s.setItem(RECENT_KEY, JSON.stringify([item(1), { id: 3 }]))
    expect(loadRecent(s)).toEqual([item(1)])
    const broken = { getItem: () => { throw new Error('denied') }, setItem: () => { throw new Error('quota') } }
    expect(loadRecent(broken)).toEqual([])
    expect(addRecent(item(1), broken)).toEqual([item(1)])
    expect(loadRecent(null)).toEqual([])
  })
})
