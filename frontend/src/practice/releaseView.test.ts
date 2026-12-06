import { describe, expect, it } from 'vitest'
import { NO_CLOCK, phaseRemainingSec, remainingLine, resultReady } from './releaseView'

describe('취소표 구간 시계', () => {
  it('서버 시각 보정을 반영해 남은 초를 올림한다', () => {
    const c = { phase: 'RELEASE' as const, endsAt: 100_000, offset: 5_000 }
    expect(phaseRemainingSec(c, 90_500)).toBe(5)
    expect(phaseRemainingSec(c, 200_000)).toBe(0)
  })
  it('끝나는 시각을 모르면 줄을 만들지 않는다', () => {
    expect(phaseRemainingSec(NO_CLOCK, 0)).toBeNull()
    expect(remainingLine(NO_CLOCK, 0)).toBeNull()
  })
  it('매진 구간과 취소표 구간 문구가 다르다', () => {
    expect(remainingLine({ phase: 'SOLD_OUT', endsAt: 61_000, offset: 0 }, 0)).toBe('취소표 구간까지 1:01')
    expect(remainingLine({ phase: 'RELEASE', endsAt: 30_000, offset: 0 }, 0)).toBe('취소표 구간 남은 시간 0:30')
    expect(remainingLine({ phase: 'OPEN', endsAt: 30_000, offset: 0 }, 0)).toBeNull()
  })
  it('결과·종료 구간에서만 결과 링크를 연다', () => {
    expect(resultReady('RESULT')).toBe(true)
    expect(resultReady('ENDED')).toBe(true)
    expect(resultReady('RELEASE')).toBe(false)
    expect(resultReady(null)).toBe(false)
  })
})
