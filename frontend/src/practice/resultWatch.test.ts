import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ApiError } from '../api/client'
import type { MyResult, RoundSummary } from '../api/types'
import { STALE_AFTER_FAILURES } from '../readPolicy'
import { RESULT_POLL_MS } from './result'
import { watchResult, type ResultWatchDeps } from './resultWatch'

const result = (outcome: MyResult['outcome']) => ({ outcome }) as MyResult
const summary = { userCount: 1 } as RoundSummary
const timeout = () => new DOMException('timeout', 'TimeoutError')

function deps(over: Partial<ResultWatchDeps> = {}) {
  return {
    fetchResult: vi.fn(async () => result('CONFIRMED')),
    fetchSummary: vi.fn(async () => summary),
    onResult: vi.fn(),
    onFail: vi.fn(),
    onStale: vi.fn(),
    ...over,
  }
}

describe('watchResult', () => {
  beforeEach(() => {
    vi.useFakeTimers()
  })
  afterEach(() => {
    vi.useRealTimers()
  })

  it('첫 조회가 일시 오류면 한 번 다시 시도한 뒤 실패를 알린다', async () => {
    const d = deps({ fetchResult: vi.fn(async () => Promise.reject(timeout())) })
    watchResult(d)
    await vi.advanceTimersByTimeAsync(60_000)
    expect(d.fetchResult).toHaveBeenCalledTimes(2)
    expect(d.onFail).toHaveBeenCalledExactlyOnceWith('error')
  })

  it('404는 다시 시도하지 않고 결과 없음으로 알린다', async () => {
    const d = deps({ fetchResult: vi.fn(async () => Promise.reject(new ApiError(404, {}))) })
    watchResult(d)
    await vi.advanceTimersByTimeAsync(60_000)
    expect(d.fetchResult).toHaveBeenCalledTimes(1)
    expect(d.onFail).toHaveBeenCalledExactlyOnceWith('missing')
  })

  it('요약만 실패하면 내 결과는 알린다', async () => {
    const d = deps({ fetchSummary: vi.fn(async () => Promise.reject(timeout())) })
    watchResult(d)
    await vi.advanceTimersByTimeAsync(0)
    expect(d.onResult).toHaveBeenCalledExactlyOnceWith(result('CONFIRMED'), null)
  })

  it('앞 응답을 받기 전에는 다음 조회를 보내지 않고, 늦은 응답도 반영한다', async () => {
    let answer: (r: MyResult) => void = () => undefined
    const fetchResult = vi
      .fn<() => Promise<MyResult>>()
      .mockResolvedValueOnce(result('IN_PROGRESS'))
      .mockImplementationOnce(() => new Promise((r) => (answer = r)))
    const d = deps({ fetchResult })
    watchResult(d)
    await vi.advanceTimersByTimeAsync(RESULT_POLL_MS * 4)
    expect(fetchResult).toHaveBeenCalledTimes(2)
    answer(result('CONFIRMED'))
    await vi.advanceTimersByTimeAsync(RESULT_POLL_MS * 4)
    expect(d.onResult).toHaveBeenLastCalledWith(result('CONFIRMED'), summary)
    expect(fetchResult).toHaveBeenCalledTimes(2)
  })

  it('폴링이 이어서 실패하면 낡음을 알리고 성공하면 해제한다', async () => {
    let down = false
    const d = deps({
      fetchResult: vi.fn(async () => {
        if (down) throw timeout()
        return result('IN_PROGRESS')
      }),
    })
    const stop = watchResult(d)
    await vi.advanceTimersByTimeAsync(0)
    down = true
    await vi.advanceTimersByTimeAsync(RESULT_POLL_MS * (STALE_AFTER_FAILURES - 1))
    expect(d.onStale).not.toHaveBeenCalledWith(true)
    await vi.advanceTimersByTimeAsync(RESULT_POLL_MS)
    expect(d.onStale).toHaveBeenLastCalledWith(true)
    down = false
    await vi.advanceTimersByTimeAsync(RESULT_POLL_MS)
    expect(d.onStale).toHaveBeenLastCalledWith(false)
    stop()
  })
})
