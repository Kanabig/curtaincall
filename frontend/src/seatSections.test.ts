import { describe, expect, it } from 'vitest'
import type { SeatInfo } from './api/types'
import { toSets } from './seatGrid'
import { floorsOf, needsSectionPicker, quotaLeft, rebase, sectionsOf, summarize } from './seatSections'

function seat(seatId: number, floor: number, section: string, row: string, number: number, x: number, y: number): SeatInfo {
  return { seatId, floor, section, row, number, x, y, grade: 'R', price: 10000, wheelchair: false }
}

const seats = [
  seat(1, 1, 'A', '1', 1, 10, 5),
  seat(2, 1, 'A', '1', 2, 11, 5),
  seat(3, 1, 'B', '1', 1, 20, 5),
  seat(4, 2, 'A', '1', 1, 10, 9),
]

describe('seatSections', () => {
  it('구역별 남은 좌석은 판매·점유를 뺀다', () => {
    const sections = sectionsOf(seats, toSets({ version: 1, held: [1], sold: [3] }))
    expect(sections.map((s) => [s.key, s.total, s.left])).toEqual([
      ['1:A', 2, 1],
      ['1:B', 1, 0],
      ['2:A', 1, 1],
    ])
    expect(floorsOf(sections).map((f) => [f.floor, f.left])).toEqual([[1, 1], [2, 1]])
  })

  it('구역이 2개 이상일 때만 선택 화면을 보여 준다', () => {
    expect(needsSectionPicker(sectionsOf(seats.slice(0, 2), toSets(null)))).toBe(false)
    expect(needsSectionPicker(sectionsOf(seats, toSets(null)))).toBe(true)
  })

  it('구역 좌표를 0부터로 옮기고 원래 최소값을 돌려준다', () => {
    const r = rebase(seats.slice(0, 3).filter((s) => s.section === 'A'))
    expect(r.minX).toBe(10)
    expect(r.minY).toBe(5)
    expect(r.seats.map((s) => [s.x, s.y])).toEqual([[0, 0], [1, 0]])
    expect(rebase([])).toEqual({ seats: [], minX: 0, minY: 0 })
  })

  it('남은 매수는 예매한 좌석과 선택을 합산해 4매에서 뺀다', () => {
    expect(quotaLeft(4, 0, 0)).toBe(4)
    expect(quotaLeft(4, 2, 1)).toBe(1)
    expect(quotaLeft(4, 2, 5)).toBe(0)
  })

  it('같은 열이면 번호를 묶어 보여 준다', () => {
    expect(summarize([seats[0], seats[1]])).toBe('1층 A구역 1열 1·2번')
    expect(summarize([seats[0], seats[2]])).toBe('1층 A구역 1열 1번, 1층 B구역 1열 1번')
    expect(summarize([])).toBe('')
  })
})
