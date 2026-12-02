import { describe, expect, it } from 'vitest'
import { etaLabel, queueProgress } from './queueView'

describe('queueView', () => {
  it('진행률은 처음 본 내 앞 인원 대비 줄어든 비율', () => {
    expect(queueProgress(1000, 1000)).toBe(0)
    expect(queueProgress(1000, 250)).toBe(0.75)
    expect(queueProgress(1000, 0)).toBe(1)
    expect(queueProgress(0, 0)).toBe(1)
    expect(queueProgress(100, 500)).toBe(0)
  })

  it('예상 입장 문구', () => {
    expect(etaLabel(30)).toBe('30초 안에')
    expect(etaLabel(0)).toBe('1초 안에')
    expect(etaLabel(61)).toBe('약 2분 뒤')
  })
})
