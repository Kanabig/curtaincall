import { ApiError } from '../api/client'
import type { MyResult, RoundSummary } from '../api/types'
import { createPoller } from '../poller'
import { STALE_AFTER_FAILURES, withRetry } from '../readPolicy'
import { RESULT_POLL_MS, shouldPollResult } from './result'

const FIRST_LOAD_RETRY_MS = [1000]

export interface ResultWatchDeps {
  fetchResult: () => Promise<MyResult>
  fetchSummary: () => Promise<RoundSummary>
  onResult: (result: MyResult, summary: RoundSummary | null) => void
  /** 첫 조회를 끝내 받지 못했다 */
  onFail: (kind: 'missing' | 'error') => void
  /** 다시 읽기가 이어서 실패해 보이는 결과가 낡았는지 */
  onStale: (stale: boolean) => void
}

/** 내 결과를 읽고, 결제 중이면 응답을 받은 뒤에 다음 조회를 건다. 반환값은 중단 함수다 */
export function watchResult(d: ResultWatchDeps): () => void {
  let polls = 0
  let failures = 0
  let last: MyResult | null = null
  let summary: RoundSummary | null = null

  const next = () => (last && shouldPollResult(last, polls) ? RESULT_POLL_MS : null)

  const load = async (alive: () => boolean) => {
    const first = last === null
    if (!first) polls++
    try {
      const result = first ? await withRetry(d.fetchResult, FIRST_LOAD_RETRY_MS) : await d.fetchResult()
      // 요약은 보조 정보라 실패해도 내 결과는 보여 준다. 앞에서 받은 것이 있으면 남긴다
      summary = await d.fetchSummary().catch(() => summary)
      if (!alive()) return null
      last = result
      failures = 0
      d.onStale(false)
      d.onResult(result, summary)
    } catch (e) {
      if (!alive()) return null
      if (first) {
        d.onFail(e instanceof ApiError && e.status === 404 ? 'missing' : 'error')
        return null
      }
      if (++failures >= STALE_AFTER_FAILURES) d.onStale(true)
    }
    return next()
  }

  const poller = createPoller({ run: load })
  poller.start()
  return poller.stop
}
