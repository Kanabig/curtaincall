import { describe, expect, it } from 'vitest'
import { fullDate, monthCells, shiftMonth, shortDate, todayKst } from './calendar'

describe('calendar', () => {
  it('KST 기준 오늘', () => {
    expect(todayKst(Date.parse('2026-11-30T15:00:00Z'))).toBe('2026-12-01')
    expect(todayKst(Date.parse('2026-11-30T14:59:59Z'))).toBe('2026-11-30')
  })
  it('해를 넘겨 이동한다', () => {
    expect(shiftMonth('2026-12', 1)).toBe('2027-01')
    expect(shiftMonth('2027-01', -1)).toBe('2026-12')
  })
  it('첫 주의 빈 칸과 말일', () => {
    const cells = monthCells('2026-11') // 11월 1일은 일요일
    expect(cells[0]).toBe('2026-11-01')
    expect(cells).toHaveLength(30)
    expect(monthCells('2026-12').slice(0, 3)).toEqual([null, null, '2026-12-01'])
    expect(monthCells('2028-02').at(-1)).toBe('2028-02-29')
  })
  it('요일 표기', () => {
    expect(shortDate('2026-11-27')).toBe('11월 27일 (금)')
    expect(fullDate('2026-11-29')).toBe('2026년 11월 29일 일요일')
  })
})
