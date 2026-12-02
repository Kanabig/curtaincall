import { describe, expect, it } from 'vitest'
import type { SeatInfo } from './api/types'
import { deadlineLabel, fullWhen, isUpcoming, reservationView, seatSummary, shortWhen } from './ticket'

const seat = (row: string, number: number, section = 'B', floor = 1): SeatInfo => ({
  seatId: number, floor, section, row, number, x: 0, y: 0, grade: '일반석', price: 15000, wheelchair: false,
})

describe('ticket', () => {
  it('KST 기준으로 일시를 쓴다', () => {
    expect(shortWhen('2026-11-25T11:00:00Z')).toBe('11.25(수) 20:00')
    expect(fullWhen('2026-11-25T11:00:00Z')).toBe('2026.11.25(수) 20:00')
  })

  it('취소 기한은 공연 전날 23:59', () => {
    expect(deadlineLabel('2026-11-25T11:00:00Z')).toBe('11.24(화) 23:59')
  })

  it('같은 열 좌석 번호를 묶는다', () => {
    expect(seatSummary([seat('3', 6), seat('3', 5)])).toBe('1층 B구역 3열 5·6번')
    expect(seatSummary([seat('3', 5), seat('4', 1)])).toBe('1층 B구역 3열 5번, 1층 B구역 4열 1번')
  })

  it('표시 상태와 탭 분류', () => {
    const now = Date.parse('2026-11-20T00:00:00Z')
    const future = '2026-11-25T11:00:00Z'
    const past = '2026-11-18T11:00:00Z'
    expect(reservationView({ status: 'CONFIRMED', sessionStartAt: future }, now)).toBe('ACTIVE')
    expect(reservationView({ status: 'CONFIRMED', sessionStartAt: past }, now)).toBe('WATCHED')
    expect(reservationView({ status: 'CANCEL_REQUESTED', sessionStartAt: future }, now)).toBe('CANCELING')
    expect(isUpcoming({ status: 'CANCELLED', sessionStartAt: future }, now)).toBe(false)
    expect(isUpcoming({ status: 'CANCEL_REQUESTED', sessionStartAt: future }, now)).toBe(true)
    expect(isUpcoming({ status: 'CONFIRMED', sessionStartAt: past }, now)).toBe(false)
  })
})
