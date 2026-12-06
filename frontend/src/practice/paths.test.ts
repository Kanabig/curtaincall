import { describe, expect, it } from 'vitest'
import { queuePath, resultPath, seatPath } from './paths'

describe('연습 경로', () => {
  it('대기열과 좌석 경로가 모두 /practice 아래다', () => {
    expect(queuePath(7)).toBe('/practice/queue/7')
    expect(seatPath(7)).toBe('/practice/sessions/7/seats')
    expect(resultPath).toBe('/practice/result')
  })
})
