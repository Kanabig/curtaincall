import { describe, expect, it } from 'vitest'
import type { OrderStatus } from '../api/types'
import { PRACTICE_PATHS, orderPanel } from './orderMessages'

const ALL: OrderStatus[] = ['PENDING_PAYMENT', 'PAYMENT_REQUESTED', 'CONFIRMED', 'FAILED', 'REFUNDING', 'REFUNDED', 'REFUND_FAILED', 'EXPIRED']

describe('연습 사이트 주문 결과 화면', () => {
  it('완료·실패·환불이 서로 다른 제목을 가진다', () => {
    const titles = ['CONFIRMED', 'FAILED', 'REFUNDED'].map((s) => orderPanel(s as OrderStatus, 7, '').title)
    expect(new Set(titles).size).toBe(3)
  })
  it('좌석을 잃어 환불될 때 이유를 안내한다', () => {
    for (const s of ['REFUNDING', 'REFUNDED'] as const) {
      expect(orderPanel(s, 7, '').desc).toContain('다른 참가자가 그 좌석을 가져갔어요')
    }
  })
  it('모든 상태가 연습 사이트 경로로만 이동하고 예매처 문구가 없다', () => {
    for (const s of ALL) {
      const p = orderPanel(s, 7, '', null)
      for (const to of [p.primary.to, p.secondary.to]) expect(to.startsWith('/')).toBe(true)
      expect(`${p.title}${p.desc}${p.primary.label}${p.secondary.label}`).not.toMatch(/예매|메일|공연 정보/)
    }
  })
  it('실패는 사유 코드별 문구를 info로 낸다', () => {
    expect(orderPanel('FAILED', 7, '', 'DECLINED').info).toContain('거절')
  })
  it('좌석 다시 고르기는 같은 회차 좌석 화면이다', () => {
    expect(orderPanel('FAILED', 7, '').primary.to).toBe(PRACTICE_PATHS.seats(7))
  })
  it('결과를 받지 못하고 끝낸 주문은 결제된 금액이 없다고 말하지 않고 자동 환불을 안내한다', () => {
    const p = orderPanel('FAILED', 7, '', 'PAYMENT_TIMEOUT')
    expect(p.desc).not.toContain('결제된 금액은 없어요')
    expect(p.desc).toContain('자동으로 환불')
  })
})
