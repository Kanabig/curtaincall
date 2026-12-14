import { describe, expect, it } from 'vitest'
import { EXPIRED_DESC, exhaustionText, limitMessage, lostMessage, releaseMissedMessage } from './seatMessages'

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
