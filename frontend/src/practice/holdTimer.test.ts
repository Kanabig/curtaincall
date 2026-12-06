import { describe, expect, it } from 'vitest'
import { isUrgent } from './holdTimer'
import { ROUND_RULES } from './lobby'

describe('점유 임박 표시', () => {
  it('라운드 점유 시간의 20% 이하에서 켜진다', () => {
    expect(isUrgent(4, ROUND_RULES.holdSeconds)).toBe(true)
    expect(isUrgent(5, ROUND_RULES.holdSeconds)).toBe(false)
    expect(isUrgent(0, 0)).toBe(false)
  })
})
