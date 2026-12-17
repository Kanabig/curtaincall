import { describe, expect, it } from 'vitest'
import { EXPIRED_DESC, exhaustionText, limitMessage, lostMessage, releaseMissedMessage, idleNotice, lostEntryText, reclaimed, roundOver } from './seatMessages'

describe('좌석 화면 안내 문구', () => {
  it('4매 한도 안내는 확보한 좌석이 있으면 합계를 말한다', () => {
    expect(limitMessage(4, 0, 4)).toBe('이 회차는 1인 4매까지예요.')
    expect(limitMessage(4, 2, 2)).toContain('확보한 2석과 고른 2석')
  })
  it('먼저 잡힌 좌석은 이름을 나열하고 없으면 알리지 않는다', () => {
    expect(lostMessage([])).toBeNull()
    expect(lostMessage(['1층 B구역 3열 6번'])).toContain('다른 참가자가 먼저 잡았어요')
  })
  it('매진과 남은 좌석 없음 문구가 다르다', () => {
    expect(exhaustionText('SOLD_OUT')?.title).toBe('매진됐어요')
    expect(exhaustionText('NONE_LEFT')?.title).toBe('남은 좌석이 없어요')
    expect(exhaustionText(null)).toBeNull()
  })
  it('예매처 문구가 남지 않는다', () => {
    expect(EXPIRED_DESC).not.toMatch(/예매|공연 정보/)
  })
  it('취소표를 먼저 잡혔을 때 실패 안내를 준다', () => {
    expect(releaseMissedMessage([])).toBeNull()
    const m = releaseMissedMessage(['A구역 3열 5번'])
    expect(m).toContain('취소표를 놓쳤어요')
    expect(m).toContain('A구역 3열 5번')
  })
})

describe('자리 회수와 라운드 종료', () => {
  it('회수 시간이 있으면 시간을 넣어 알리고, 0이면 알리지 않는다', () => {
    expect(idleNotice(60)).toContain('1분')
    expect(idleNotice(0)).toBeNull()
  })

  it('입장 상태가 아니면 회수된 것으로 본다', () => {
    expect(reclaimed({ status: 'ADMITTED', entryToken: 't', expiresAt: '2026-12-16T00:00:00Z' })).toBe(false)
    expect(reclaimed({ status: 'EXPIRED' })).toBe(true)
  })

  it('확정한 예매가 있으면 자리를 회수당했다고 하지 않는다', () => {
    expect(lostEntryText(0).desc).toContain('점유하지 않은 시간')
    expect(lostEntryText(1).desc).not.toContain('점유하지 않은 시간')
  })

  it('그 회차 크기의 라운드가 진행 구간을 벗어나면 끝난 것이다', () => {
    const list = (phase: 'IDLE' | 'WAITING' | 'RUNNING' | 'ENDED') => ({
      serverTime: '',
      rounds: [{ scale: 'MEDIUM' as const, phase, opensInSeconds: null, participants: 1, bots: 1, seats: 1 }],
    })
    expect(roundOver(list('RUNNING'), 'MEDIUM')).toBe(false)
    expect(roundOver(list('ENDED'), 'MEDIUM')).toBe(true)
    expect(roundOver(list('WAITING'), 'MEDIUM')).toBe(true)
    expect(roundOver(list('ENDED'), 'SMALL')).toBe(false)
    expect(roundOver({ serverTime: '', rounds: [] }, 'MEDIUM')).toBe(false)
  })
})
