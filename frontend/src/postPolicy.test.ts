import { describe, expect, it, vi } from 'vitest'
import { ApiError } from './api/client'
import type { OrderStatus } from './api/types'
import { lostSeats, sendAgain, startPaymentChecked } from './postPolicy'

const timeout = () => new DOMException('timeout', 'TimeoutError')
const status = (...values: OrderStatus[]) => {
  const fn = vi.fn<() => Promise<OrderStatus>>()
  values.forEach((v) => fn.mockResolvedValueOnce(v))
  return fn
}

describe('점유·주문 재시도', () => {
  it('결과를 모르면 한 번 더 보낸다', async () => {
    const send = vi.fn().mockRejectedValueOnce(timeout()).mockResolvedValueOnce('ok')
    await expect(sendAgain(send)).resolves.toBe('ok')
    expect(send).toHaveBeenCalledTimes(2)
  })
  it('서버가 거절한 요청은 다시 보내지 않는다', async () => {
    const send = vi.fn().mockRejectedValue(new ApiError(409, { code: 'SEAT_ALREADY_HELD' }))
    await expect(sendAgain(send)).rejects.toThrow()
    expect(send).toHaveBeenCalledTimes(1)
  })
})

describe('결제 시작', () => {
  it('응답을 못 받았어도 주문이 진행 중이면 다시 보내지 않는다', async () => {
    const start = vi.fn().mockRejectedValue(timeout())
    await startPaymentChecked(start, status('PAYMENT_REQUESTED'))
    expect(start).toHaveBeenCalledTimes(1)
  })
  it('아직 결제 전이면 다시 보낸다', async () => {
    const start = vi.fn().mockRejectedValueOnce(new ApiError(504, { code: 'UPSTREAM_TIMEOUT' })).mockResolvedValueOnce({})
    await startPaymentChecked(start, status('PENDING_PAYMENT'))
    expect(start).toHaveBeenCalledTimes(2)
  })
  it('두 번 모두 실패하고 결제 전이면 에러를 알린다', async () => {
    const start = vi.fn().mockRejectedValue(timeout())
    await expect(startPaymentChecked(start, status('PENDING_PAYMENT', 'PENDING_PAYMENT'))).rejects.toThrow()
    expect(start).toHaveBeenCalledTimes(2)
  })
})

describe('놓친 좌석', () => {
  it('점유 결과를 모르는 좌석은 남이 가져간 것으로 보지 않는다', () => {
    expect(lostSeats([1, 2, 3], new Set([1, 2]), [])).toEqual([1, 2])
    expect(lostSeats([1, 2, 3], new Set([1, 2]), [1, 2])).toEqual([])
    expect(lostSeats([1, 2, 3], new Set([1, 3]), [1])).toEqual([3])
  })
})
