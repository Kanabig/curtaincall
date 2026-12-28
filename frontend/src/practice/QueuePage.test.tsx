import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api } from '../api'
import type { QueueEntry } from '../api/types'
import QueuePage from './QueuePage'
import { ADMITTED_TITLE } from './tabNotice'

// DOM 없이 화면을 함수로 부르고, 모아 둔 effect를 직접 실행해 폴링 루프만 돌린다
const effects = vi.hoisted(() => [] as (() => void | (() => void))[])
vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  useState: (initial: unknown) => [typeof initial === 'function' ? (initial as () => unknown)() : initial, () => undefined],
  useRef: (initial: unknown) => ({ current: initial }),
  useMemo: (create: () => unknown) => create(),
  useEffect: (effect: () => void | (() => void)) => void effects.push(effect),
}))
vi.mock('react-router-dom', () => ({
  Navigate: () => null,
  Link: () => null,
  useNavigate: () => () => undefined,
  useLocation: () => ({ pathname: '/queue', state: null }),
  useParams: () => ({ sessionId: '7' }),
}))
vi.mock('../usePoll', () => ({ usePoll: () => undefined }))
vi.mock('../api', () => ({ api: { enterQueue: vi.fn(), queueStatus: vi.fn() } }))
vi.mock('../api/client', async (original) => ({
  ...(await original<typeof import('../api/client')>()),
  tokenStore: { get: () => 'token' },
  onTokenChange: () => () => undefined,
}))
vi.mock('../entryToken', () => ({ entryTokens: { get: () => null, set: () => undefined } }))

const waiting: QueueEntry = { status: 'WAITING', position: 2, ahead: 1, etaSeconds: 5, pollAfterMs: 1000 }
const doc = { title: '원래 제목', hidden: true, addEventListener: vi.fn(), removeEventListener: vi.fn() }

describe('숨은 탭의 순번 조회', () => {
  let cleanups: (() => void)[] = []

  beforeEach(() => {
    vi.useFakeTimers()
    vi.stubGlobal('document', doc)
    vi.mocked(api.enterQueue).mockResolvedValue(waiting)
    effects.length = 0
    QueuePage()
    cleanups = effects.map((effect) => effect()).filter((c) => typeof c === 'function')
  })
  afterEach(() => {
    cleanups.forEach((cleanup) => cleanup())
    vi.useRealTimers()
    vi.unstubAllGlobals()
  })

  it('응답을 받은 뒤에만 다음 조회를 예약하고, 숨은 상태에서도 이어 간다', async () => {
    let respond: (entry: QueueEntry) => void = () => undefined
    vi.mocked(api.queueStatus).mockImplementation(() => new Promise((resolve) => (respond = resolve)))

    await vi.advanceTimersByTimeAsync(1000)
    expect(api.queueStatus).toHaveBeenCalledTimes(1)

    // 응답이 없으면 간격이 몇 번 지나도 더 묻지 않는다
    await vi.advanceTimersByTimeAsync(5000)
    expect(api.queueStatus).toHaveBeenCalledTimes(1)

    respond(waiting)
    await vi.advanceTimersByTimeAsync(999)
    expect(api.queueStatus).toHaveBeenCalledTimes(1)
    await vi.advanceTimersByTimeAsync(1)
    expect(api.queueStatus).toHaveBeenCalledTimes(2)

    respond({ status: 'ADMITTED', entryToken: 't', expiresAt: '2026-01-01T00:00:00Z' })
    await vi.advanceTimersByTimeAsync(0)
    expect(doc.title).toBe(ADMITTED_TITLE)
  })
})
