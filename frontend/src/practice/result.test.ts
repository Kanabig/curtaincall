import { describe, expect, it } from 'vitest'
import type { MyResult, RoundSummary } from '../api/types'
import { formatMs, loadRoundId, myRank, resultKind, stages, suggestions } from './result'

const base: MyResult = {
  roundId: 1, label: '참가자 1', outcome: 'CONFIRMED', queuePosition: 5,
  enteredAt: '2026-12-06T00:00:00Z', admittedAt: '2026-12-06T00:00:02Z', firstAttemptAt: '2026-12-06T00:00:03Z',
  firstHoldAt: '2026-12-06T00:00:04Z', holdAttempts: 3, holdConflicts: 2, paymentMillis: 1500, history: [],
}
const summary = (me: boolean): RoundSummary => ({
  roundId: 1, outcome: 'SOLD_OUT', saleOpenAt: null, soldOutMillis: 9000, userCount: 1, botCount: 9,
  results: { confirmed: 1, refunded: 0, cancelled: 0, missed: 0 },
  botReaction: { bots: 9, min: 200, median: 500, p90: 900, max: 1500 },
  top: [{ label: '참가자 2', bot: true, me: false, confirmedAfterMillis: 1 }, { label: '참가자 1', bot: false, me, confirmedAfterMillis: 2 }],
})

describe('결과 계산', () => {
  it('단계별 시간을 구한다', () => {
    expect(stages(base).map((s) => s.ms)).toEqual([2000, 2000, 1500])
  })
  it('거치지 않은 단계는 null', () => {
    const r = { ...base, admittedAt: null, firstHoldAt: null, paymentMillis: null }
    expect(stages(r).map((s) => s.ms)).toEqual([null, null, null])
    expect(formatMs(null)).toBe('-')
  })
  it('순위는 top 목록 위치, 없으면 null', () => {
    expect(myRank(summary(true))).toBe(2)
    expect(myRank(summary(false))).toBeNull()
    expect(myRank(null)).toBeNull()
  })
  it('참가만 한 경우를 구분한다', () => {
    const r = { ...base, outcome: 'MISSED' as const, queuePosition: null, enteredAt: null, admittedAt: null, firstAttemptAt: null, firstHoldAt: null }
    expect(resultKind(r)).toBe('joinedOnly')
    expect(resultKind(base)).toBe('played')
    expect(resultKind(null)).toBe('none')
    expect(suggestions(r, null)[0]).toContain('대기열에 들어가지 못했어요')
  })
  it('봇보다 느리고 좌석을 놓치면 제안이 붙는다', () => {
    const tips = suggestions({ ...base, firstAttemptAt: '2026-12-06T00:00:05Z' }, summary(true))
    expect(tips.some((t) => t.includes('봇은 중앙값'))).toBe(true)
    expect(tips.some((t) => t.includes('2번'))).toBe(true)
  })
  it('라운드 ID는 쿼리를 먼저 보고 잘못된 값은 버린다', () => {
    expect(loadRoundId('?round=7')).toBe(7)
    expect(loadRoundId('?round=abc')).toBeNull()
  })
})
