/** 한 번 조회하고 다음 조회까지의 간격(ms)을 돌려준다. null이면 끝낸다. 예외는 안에서 처리한다 */
export type PollRun = (alive: () => boolean) => Promise<number | null>

export interface Visibility {
  hidden: () => boolean
  subscribe: (listener: () => void) => () => void
}

export interface PollerOptions {
  run: PollRun
  /** 숨은 탭에서 요청을 쉴지(pause) 계속 보낼지(run). 어느 쪽이든 탭으로 돌아오면 바로 조회한다 */
  hidden?: 'pause' | 'run'
  initialDelayMs?: number
  visibility?: Visibility
}

export interface Poller {
  start: () => void
  /** 주기를 기다리지 않고 조회한다. 요청 중이면 응답을 받은 직후에 한 번 더 조회한다 */
  pollNow: () => void
  stop: () => void
}

const documentVisibility: Visibility = {
  hidden: () => typeof document !== 'undefined' && document.hidden,
  subscribe: (listener) => {
    if (typeof document === 'undefined') return () => undefined
    document.addEventListener('visibilitychange', listener)
    return () => document.removeEventListener('visibilitychange', listener)
  },
}

/** 같은 조회를 한 번에 하나만 보내는 반복 조회 */
export function createPoller({ run, hidden = 'run', initialDelayMs = 0, visibility = documentVisibility }: PollerOptions): Poller {
  let timer: ReturnType<typeof setTimeout> | undefined
  let off: () => void = () => undefined
  let started = false
  let stopped = false
  let running = false
  let again = false

  const alive = () => !stopped

  const stop = () => {
    stopped = true
    clearTimeout(timer)
    off()
  }

  const tick = async () => {
    if (!started || stopped) return
    if (running) {
      again = true
      return
    }
    clearTimeout(timer)
    // 쉬는 동안에는 타이머를 두지 않는다. 탭으로 돌아올 때 다시 시작한다
    if (hidden === 'pause' && visibility.hidden()) return
    running = true
    again = false
    const next = await run(alive)
    running = false
    if (stopped) return
    if (next === null) stop()
    else if (again) void tick()
    else timer = setTimeout(() => void tick(), next)
  }

  return {
    start() {
      if (started || stopped) return
      started = true
      off = visibility.subscribe(() => {
        if (!visibility.hidden()) void tick()
      })
      if (initialDelayMs > 0) timer = setTimeout(() => void tick(), initialDelayMs)
      else void tick()
    },
    pollNow: () => void tick(),
    stop,
  }
}
