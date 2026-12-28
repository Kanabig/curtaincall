import { useCallback, useEffect, useRef } from 'react'
import { createPoller, type Poller, type PollRun, type PollerOptions } from './poller'

interface UsePollOptions {
  hidden?: PollerOptions['hidden']
  /** 첫 조회까지의 지연. 함수면 시작할 때 읽는다. 값이나 함수가 바뀌면 다시 시작한다 */
  initialDelayMs?: number | (() => number)
}

/** run이 바뀌면 다시 시작하고 null이면 쉰다. 반환값은 바로 조회하는 함수다 */
export function usePoll(run: PollRun | null, { hidden, initialDelayMs }: UsePollOptions = {}): () => void {
  const poller = useRef<Poller | null>(null)
  useEffect(() => {
    if (!run) return
    const delay = typeof initialDelayMs === 'function' ? initialDelayMs() : initialDelayMs
    const p = createPoller({ run, hidden, initialDelayMs: delay })
    poller.current = p
    p.start()
    return () => {
      p.stop()
      poller.current = null
    }
  }, [run, hidden, initialDelayMs])
  return useCallback(() => poller.current?.pollNow(), [])
}
