import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createPoller, type PollRun, type Visibility } from './poller'

function tab() {
  let hidden = false
  const listeners = new Set<() => void>()
  const visibility: Visibility = {
    hidden: () => hidden,
    subscribe: (l) => {
      listeners.add(l)
      return () => listeners.delete(l)
    },
  }
  return {
    visibility,
    listeners,
    show(visible: boolean) {
      hidden = !visible
      listeners.forEach((l) => l())
    },
  }
}

/** 응답을 직접 돌려주는 run */
function manual() {
  const answers: ((next: number | null) => void)[] = []
  const run = vi.fn<PollRun>(() => new Promise((r) => answers.push(r)))
  const answer = async (next: number | null) => {
    answers.shift()!(next)
    await vi.advanceTimersByTimeAsync(0)
  }
  return { run, answer }
}

describe('createPoller', () => {
  beforeEach(() => {
    vi.useFakeTimers()
  })
  afterEach(() => {
    vi.useRealTimers()
  })

  it('run이 돌려준 간격으로 반복하고 null이면 끝낸다', async () => {
    const t = tab()
    const run = vi.fn<PollRun>().mockResolvedValueOnce(1000).mockResolvedValueOnce(3000).mockResolvedValue(null)
    createPoller({ run, visibility: t.visibility }).start()
    await vi.advanceTimersByTimeAsync(999)
    expect(run).toHaveBeenCalledTimes(1)
    await vi.advanceTimersByTimeAsync(1)
    expect(run).toHaveBeenCalledTimes(2)
    await vi.advanceTimersByTimeAsync(3000)
    expect(run).toHaveBeenCalledTimes(3)
    t.show(false)
    t.show(true)
    await vi.advanceTimersByTimeAsync(60_000)
    expect(run).toHaveBeenCalledTimes(3)
    expect(t.listeners.size).toBe(0)
  })

  it('첫 조회를 늦출 수 있다', async () => {
    const run = vi.fn<PollRun>().mockResolvedValue(null)
    createPoller({ run, initialDelayMs: 500, visibility: tab().visibility }).start()
    await vi.advanceTimersByTimeAsync(499)
    expect(run).not.toHaveBeenCalled()
    await vi.advanceTimersByTimeAsync(1)
    expect(run).toHaveBeenCalledTimes(1)
  })

  it('응답이 늦으면 다음 요청을 보내지 않고, 그사이 요청한 조회는 응답 직후 한 번만 한다', async () => {
    const t = tab()
    const { run, answer } = manual()
    const poller = createPoller({ run, visibility: t.visibility })
    poller.start()
    await vi.advanceTimersByTimeAsync(60_000)
    poller.pollNow()
    poller.pollNow()
    t.show(true)
    expect(run).toHaveBeenCalledTimes(1)
    await answer(1000)
    expect(run).toHaveBeenCalledTimes(2)
    await answer(1000)
    expect(run).toHaveBeenCalledTimes(2)
  })

  it.each(['pause', 'run'] as const)('%s: 탭으로 돌아오면 주기를 기다리지 않는다', async (hidden) => {
    const t = tab()
    const run = vi.fn<PollRun>().mockResolvedValue(5000)
    createPoller({ run, hidden, visibility: t.visibility }).start()
    await vi.advanceTimersByTimeAsync(0)
    t.show(false)
    await vi.advanceTimersByTimeAsync(20_000)
    expect(run).toHaveBeenCalledTimes(hidden === 'pause' ? 1 : 5)
    const before = run.mock.calls.length
    t.show(true)
    expect(run).toHaveBeenCalledTimes(before + 1)
    await vi.advanceTimersByTimeAsync(5000)
    expect(run).toHaveBeenCalledTimes(before + 2)
  })

  it('stop 뒤에는 조회하지 않고, 받는 중이던 응답은 alive로 버린다', async () => {
    const t = tab()
    const { run, answer } = manual()
    const poller = createPoller({ run, visibility: t.visibility })
    poller.start()
    const alive = run.mock.calls[0][0]
    poller.pollNow()
    poller.stop()
    expect(alive()).toBe(false)
    await answer(1000)
    poller.pollNow()
    t.show(true)
    await vi.advanceTimersByTimeAsync(60_000)
    expect(run).toHaveBeenCalledTimes(1)
    expect(t.listeners.size).toBe(0)
  })
})
