import { describe, expect, it } from 'vitest'
import { NO_CLOCK, closedWhileWaiting, phaseRemainingSec, releaseEnded, releaseRetryMs, remainingLine, resultReady } from './releaseView'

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

describe('취소표 기다리기', () => {
  it('0.8~1.2초 간격으로 다시 시도한다', () => {
    expect(releaseRetryMs(0)).toBe(800)
    expect(releaseRetryMs(0.999)).toBeLessThan(1200)
  })
  it('기다리던 중 회차가 닫히면 구간 종료로 본다', () => {
    expect(closedWhileWaiting('SESSION_NOT_ON_SALE', true, false)).toBe(true)
    expect(closedWhileWaiting('SESSION_NOT_ON_SALE', true, true)).toBe(false)
    expect(closedWhileWaiting('SESSION_NOT_ON_SALE', false, false)).toBe(false)
    expect(closedWhileWaiting('SESSION_SOLD_OUT', true, false)).toBe(false)
  })
  it('구간이 바뀌거나 다음 라운드로 넘어가면 끝난 것이다', () => {
    expect(releaseEnded({ sessionId: 7, phase: 'RELEASE' }, '7')).toBe(false)
    expect(releaseEnded({ sessionId: 7, phase: 'RESULT' }, '7')).toBe(true)
    expect(releaseEnded({ sessionId: 8, phase: 'RELEASE' }, '7')).toBe(true)
    expect(releaseEnded({ sessionId: null, phase: null }, '7')).toBe(true)
  })
})
