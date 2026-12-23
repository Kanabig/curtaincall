import { describe, expect, it, vi } from 'vitest'
import { ApiError } from './api/client'
import { withRetry } from './readPolicy'

describe('withRetry', () => {
  it('일시 오류는 다시 시도해 성공한 값을 돌려준다', async () => {
    const load = vi.fn().mockRejectedValueOnce(new ApiError(503, {})).mockResolvedValue('ok')
    await expect(withRetry(load, [0])).resolves.toBe('ok')
    expect(load).toHaveBeenCalledTimes(2)
  })

  it('횟수를 다 쓰면 마지막 오류를 던진다', async () => {
    const load = vi.fn().mockRejectedValue(new DOMException('timeout', 'TimeoutError'))
    await expect(withRetry(load, [0])).rejects.toHaveProperty('name', 'TimeoutError')
    expect(load).toHaveBeenCalledTimes(2)
  })

  it('4xx는 다시 시도하지 않는다', async () => {
    const load = vi.fn().mockRejectedValue(new ApiError(404, {}))
    await expect(withRetry(load, [0, 0])).rejects.toBeInstanceOf(ApiError)
    expect(load).toHaveBeenCalledTimes(1)
  })
})
