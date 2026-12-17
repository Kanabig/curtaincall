import { describe, expect, it } from 'vitest'
import { roundTitle, saveRound, sessionScale } from './lobby'
import { loadScale, parseScale, saveScale, scaleSummary, type RoundListItem } from './roundScale'

const item: RoundListItem = { scale: 'MEDIUM', phase: 'WAITING', opensInSeconds: 12, participants: 1, bots: 799, seats: 1000 }

describe('라운드 크기', () => {
  it('저장한 적 없거나 잘못된 값이면 소형이다', () => {
    expect(loadScale()).toBe('SMALL')
    expect(parseScale('large')).toBe('SMALL')
    expect(parseScale(null)).toBe('SMALL')
    expect(parseScale('LARGE')).toBe('LARGE')
  })
  it('회차의 크기는 고른 크기를 바꿔도 유지된다', () => {
    saveRound({ sessionId: 21, roundId: 3, scale: 'MEDIUM' })
    saveScale('LARGE')
    saveRound({ sessionId: 22, roundId: 4, scale: 'LARGE' })
    expect(loadScale()).toBe('LARGE')
    expect(sessionScale('21')).toBe('MEDIUM')
    expect(roundTitle('21')).toBe('중형 라운드 #3')
    expect(roundTitle('22')).toBe('대형 라운드 #4')
    expect(sessionScale('99')).toBe('LARGE')
  })
  it('상태에 따라 설명을 만든다', () => {
    expect(scaleSummary(item, 2)).toBe('1,000석 · 봇 799명 · 오픈까지 0:10')
    expect(scaleSummary(item, 20)).toBe('1,000석 · 봇 799명 · 곧 오픈')
    expect(scaleSummary({ ...item, phase: 'RUNNING' }, 0)).toBe('1,000석 · 봇 799명 · 진행 중')
    expect(scaleSummary({ ...item, phase: 'ENDED' }, 0)).toBe('1,000석 · 봇 799명 · 결과 발표')
    expect(scaleSummary({ ...item, phase: 'IDLE', bots: 0, seats: 0 }, 0)).toBe('참가하면 시작돼요')
  })
})
