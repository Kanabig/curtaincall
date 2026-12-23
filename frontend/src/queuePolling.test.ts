import { describe, expect, it } from 'vitest'
import { ApiError } from './api/client'
import { DEFAULT_RETRY_MS, QUEUE_TIMEOUT_MS, enterRetryDelay, isTerminalQueueError, pollRetryDelay, retryDelay } from './queuePolling'

describe('isTerminalQueueError', () => {
  it.each([
    [404, 'SESSION_NOT_FOUND'],
    [409, 'SESSION_NOT_ON_SALE'],
    [409, 'SESSION_SOLD_OUT'],
    [403, 'FORBIDDEN'],
    [400, 'INVALID_REQUEST'],
  ])('%i %s 는 폴링을 멈춘다', (status, code) => {
    expect(isTerminalQueueError(new ApiError(status, { code }))).toBe(true)
  })

  it.each([
    [401, 'UNAUTHORIZED'],
    [429, 'TOO_MANY_REQUESTS'],
    [503, 'QUEUE_UNAVAILABLE'],
    [500, 'INTERNAL_ERROR'],
    [502, undefined],
    [408, undefined],
  ])('%i %s 는 계속 재시도한다', (status, code) => {
    expect(isTerminalQueueError(new ApiError(status, { code }))).toBe(false)
  })

  it('네트워크 오류는 계속 재시도한다', () => {
    expect(isTerminalQueueError(new TypeError('Failed to fetch'))).toBe(false)
  })
})

describe('retryDelay', () => {
  it('마지막 pollAfterMs를 쓴다', () => expect(retryDelay(5000)).toBe(5000))
  it('없으면 기본값', () => {
    expect(retryDelay()).toBe(DEFAULT_RETRY_MS)
    expect(retryDelay(0)).toBe(DEFAULT_RETRY_MS)
  })
})

describe('pollRetryDelay', () => {
  const timeout = new DOMException('timed out', 'TimeoutError')

  it('타임아웃은 1초 안에 다시 묻는다', () => expect(pollRetryDelay(timeout, 5000)).toBe(1000))
  it('그 밖의 실패는 retryDelay를 따른다', () => expect(pollRetryDelay(new TypeError('net'), 5000)).toBe(5000))
  it('가장 긴 폴링 간격(6초)에서 한 번 멈춰도 라운드 admit-stale 10초를 넘지 않는다', () => {
    expect(6000 + QUEUE_TIMEOUT_MS + pollRetryDelay(timeout, 6000)).toBeLessThanOrEqual(10_000)
  })
})

describe('enterRetryDelay', () => {
  it.each([new ApiError(429, {}), new ApiError(502, {}), new ApiError(503, {}), new TypeError('Failed to fetch')])(
    '%s 는 간격을 늘리며 세 번 다시 시도한다',
    (e) => {
      expect([0, 1, 2, 3].map((n) => enterRetryDelay(e, n))).toEqual([1000, 2000, 4000, null])
    },
  )

  it.each([400, 401, 403, 404, 409, 500, 504])('%i 는 다시 시도하지 않는다', (status) => {
    expect(enterRetryDelay(new ApiError(status, {}), 0)).toBeNull()
  })

  it('타임아웃은 이미 오래 기다린 것이라 다시 시도하지 않는다', () => {
    expect(enterRetryDelay(new DOMException('timed out', 'TimeoutError'), 0)).toBeNull()
  })
})
