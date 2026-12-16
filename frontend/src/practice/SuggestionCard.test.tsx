import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it } from 'vitest'
import type { MyResult } from '../api/types'
import SuggestionCard from './SuggestionCard'

// 대기열·입장·점유까지 마치고 충돌이 없는 기록
const held: MyResult = {
  roundId: 1, label: '1회', outcome: 'IN_PROGRESS', queuePosition: 3,
  enteredAt: '2026-01-01T00:00:00Z', admittedAt: '2026-01-01T00:00:01Z',
  firstAttemptAt: '2026-01-01T00:00:02Z', firstHoldAt: '2026-01-01T00:00:02Z',
  holdAttempts: 1, holdConflicts: 0, paymentMillis: null, history: [],
}

describe('다음에 해 볼 것 카드', () => {
  it.each(['IN_PROGRESS', 'MISSED'] as const)('%s에 제안이 없으면 카드를 그리지 않는다', (outcome) => {
    expect(renderToStaticMarkup(<SuggestionCard result={{ ...held, outcome }} />)).toBe('')
  })
  it('제안이 있으면 목록을 보여 준다', () => {
    const out = renderToStaticMarkup(<SuggestionCard result={{ ...held, holdConflicts: 2 }} />)
    expect(out).toContain('다음에 해 볼 것')
    expect(out).toContain('<li>')
  })
})
