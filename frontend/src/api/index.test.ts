import { afterEach, describe, expect, it, vi } from 'vitest'
import { POST_TIMEOUT_MS } from '../postPolicy'
import { READ_TIMEOUT_MS } from '../readPolicy'
import { api } from '.'

describe('요청 타임아웃', () => {
  afterEach(() => {
    vi.restoreAllMocks()
    vi.unstubAllGlobals()
  })

  it.each([
    ['내 결과', () => api.rounds.myResult(1), READ_TIMEOUT_MS],
    ['라운드 요약', () => api.rounds.summary(1), READ_TIMEOUT_MS],
    ['대기실 참가', () => api.lobby.join('SMALL'), READ_TIMEOUT_MS],
    ['참가 확인', () => api.lobby.heartbeat('SMALL'), READ_TIMEOUT_MS],
    ['게스트 발급', () => api.guest('닉네임'), POST_TIMEOUT_MS],
  ])('%s 요청에 상한을 둔다', async (_name, call, ms) => {
    const spy = vi.spyOn(AbortSignal, 'timeout')
    vi.stubGlobal('localStorage', { getItem: () => null, setItem: () => undefined, removeItem: () => undefined })
    vi.stubGlobal('fetch', vi.fn(async () => new Response('{}')))
    await call()
    expect(spy).toHaveBeenCalledExactlyOnceWith(ms)
  })
})
