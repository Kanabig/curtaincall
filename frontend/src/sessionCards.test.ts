import { describe, expect, it } from 'vitest'
import type { SessionItem } from './api/types'
import { cardOf, dayChip, formatOpenCountdown, groupByDay, minPrice, slotLabel } from './sessionCards'

function session(id: number, startAt: string, saleState: SessionItem['saleState']): SessionItem {
  return { id, startAt, saleOpenAt: '2026-11-24T10:00:00+09:00', saleState, prices: [{ grade: '일반석', price: 15000 }], admissionPerSecond: 100, maxActiveUsers: 1000 }
}

describe('sessionCards', () => {
  it('한국 시각 기준으로 날짜와 시각을 표기한다', () => {
    expect(slotLabel('2026-11-25T11:00:00Z')).toBe('11.25(수) 20:00')
    expect(dayChip('2026-11-25T11:00:00Z')).toBe('11.25 수')
    // UTC로는 전날이지만 한국 시각으로는 26일 새벽
    expect(dayChip('2026-11-25T16:00:00Z')).toBe('11.26 목')
  })

  it('같은 날 회차를 한 칩으로 묶고 순서를 유지한다', () => {
    const groups = groupByDay([
      session(1, '2026-11-25T05:00:00Z', 'ON_SALE'),
      session(2, '2026-11-25T11:00:00Z', 'ON_SALE'),
      session(3, '2026-11-26T11:00:00Z', 'SCHEDULED'),
    ])
    expect(groups.map((g) => [g.label, g.sessions.map((s) => s.id)])).toEqual([
      ['11.25 수', [1, 2]],
      ['11.26 목', [3]],
    ])
  })

  it('판매 예정은 오픈 대기와 카운트다운, 판매 중지는 꺼진 버튼', () => {
    const scheduled = cardOf(session(1, '2026-11-26T11:00:00Z', 'SCHEDULED'))
    expect(scheduled.action).toEqual({ label: '오픈 대기', enabled: true, kind: 'outline' })
    expect(scheduled.countdown).toBe(true)
    const stopped = cardOf(session(2, '2026-11-26T11:00:00Z', 'SUSPENDED'))
    expect(stopped.stateLabel).toBe('판매 중지')
    expect(stopped.action.enabled).toBe(false)
    expect(cardOf(session(3, '2026-11-26T11:00:00Z', 'ON_SALE')).action.label).toBe('예매하기')
  })

  it('카운트다운은 hh:mm:ss, 하루 넘으면 일수를 붙인다', () => {
    expect(formatOpenCountdown(10 * 3600 + 42 * 60 + 17)).toBe('10:42:17')
    expect(formatOpenCountdown(-5)).toBe('00:00:00')
    expect(formatOpenCountdown(86400 + 61)).toBe('1일 00:01:01')
  })

  it('최저가는 모든 회차의 가격표에서 고른다', () => {
    expect(minPrice([])).toBeNull()
    const a = session(1, '2026-11-25T11:00:00Z', 'ON_SALE')
    const b = { ...session(2, '2026-11-26T11:00:00Z', 'ON_SALE'), prices: [{ grade: 'S', price: 9000 }] }
    expect(minPrice([a, b])).toBe(9000)
  })
})
