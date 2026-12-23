import { describe, expect, it } from 'vitest'
import { ApiError, errorMessage } from '../api/client'
import { releaseFailure } from './releaseHold'

const error = (status: number, code: string) => new ApiError(status, { code })

describe('점유 해제 실패', () => {
  it('결제 중이면 점유를 남기고 주문 화면으로 보낸다', () => {
    const e = error(409, 'HOLD_PAYMENT_IN_PROGRESS')
    expect(releaseFailure(e, 'o1')).toEqual({ keepHold: true, showError: true, to: '/orders/o1' })
    expect(errorMessage(e)).toContain('결제가 진행 중')
  })
  it('결제 중인데 주문 ID를 모르면 점유만 남기고 안내한다', () => {
    expect(releaseFailure(error(409, 'HOLD_PAYMENT_IN_PROGRESS'), null)).toEqual({ keepHold: true, showError: true, to: null })
  })
  it('이미 풀린 점유는 조용히 지운다', () => {
    expect(releaseFailure(error(404, 'HOLD_NOT_FOUND'), 'o1')).toEqual({ keepHold: false, showError: false, to: null })
  })
  it('그 밖의 실패는 점유를 지우고 안내한다', () => {
    expect(releaseFailure(new TypeError('net'), 'o1')).toEqual({ keepHold: false, showError: true, to: null })
  })
})
