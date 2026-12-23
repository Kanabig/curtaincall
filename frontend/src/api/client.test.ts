import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ApiError, request, tokenStore } from './client'

function memoryStorage() {
  const m = new Map<string, string>()
  return {
    getItem: (k: string) => m.get(k) ?? null,
    setItem: (k: string, v: string) => void m.set(k, v),
    removeItem: (k: string) => void m.delete(k),
  }
}

const json = (status: number, body: unknown) =>
  new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } })

describe('request: 401 → refresh', () => {
  const calls: { url: string; auth: string | null }[] = []
  let handler: (url: string, n: number) => Response

  beforeEach(() => {
    vi.stubGlobal('localStorage', memoryStorage())
    tokenStore.set({ accessToken: 'old-access', refreshToken: 'old-refresh' })
    calls.length = 0
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        const auth = (init?.headers as Record<string, string> | undefined)?.Authorization ?? null
        calls.push({ url, auth })
        return handler(url, calls.length)
      }),
    )
  })
  afterEach(() => vi.unstubAllGlobals())

  it('401이면 refresh로 토큰을 갈아 끼우고 원래 요청을 한 번 다시 보낸다', async () => {
    handler = (url, n) => {
      if (url === '/api/v1/auth/refresh') return json(200, { accessToken: 'new-access', refreshToken: 'new-refresh' })
      return n === 1 ? json(401, { code: 'UNAUTHORIZED' }) : json(200, { ok: true })
    }
    await expect(request('/users/me', { auth: true })).resolves.toEqual({ ok: true })
    expect(calls.map((c) => c.url)).toEqual(['/api/v1/users/me', '/api/v1/auth/refresh', '/api/v1/users/me'])
    expect(calls[2].auth).toBe('Bearer new-access')
    expect(tokenStore.get()).toEqual({ accessToken: 'new-access', refreshToken: 'new-refresh' })
  })

  it('동시에 401을 받아도 refresh는 한 번만 보낸다', async () => {
    handler = (url) => {
      if (url === '/api/v1/auth/refresh') return json(200, { accessToken: 'a2', refreshToken: 'r2' })
      return calls.filter((c) => c.url === url).length <= 2 && calls.find((c) => c.auth === 'Bearer a2') === undefined
        ? json(401, {})
        : json(200, {})
    }
    await Promise.all([request('/users/me', { auth: true }), request('/reservations', { auth: true })])
    expect(calls.filter((c) => c.url === '/api/v1/auth/refresh')).toHaveLength(1)
  })

  it('refresh가 실패하면 토큰을 지우고 원래 401을 던진다', async () => {
    handler = (url) => (url === '/api/v1/auth/refresh' ? json(401, { code: 'INVALID_REFRESH_TOKEN' }) : json(401, { code: 'UNAUTHORIZED' }))
    await expect(request('/users/me', { auth: true })).rejects.toMatchObject({ status: 401 })
    expect(tokenStore.get()).toBeNull()
    expect(calls.filter((c) => c.url === '/api/v1/users/me')).toHaveLength(1)
  })

  it('다른 탭이 이미 회전했으면 refresh를 보내지 않고 저장된 토큰으로 재시도한다', async () => {
    handler = (_url, n) => {
      if (n === 1) {
        // 요청이 나간 사이 다른 탭이 새 토큰을 저장했다
        tokenStore.set({ accessToken: 'tab2-access', refreshToken: 'tab2-refresh' })
        return json(401, { code: 'UNAUTHORIZED' })
      }
      return json(200, { ok: true })
    }

    await expect(request('/users/me', { auth: true })).resolves.toEqual({ ok: true })

    expect(calls.map((c) => c.url)).toEqual(['/api/v1/users/me', '/api/v1/users/me'])
    expect(calls[1].auth).toBe('Bearer tab2-access')
    expect(tokenStore.get()).toEqual({ accessToken: 'tab2-access', refreshToken: 'tab2-refresh' })
  })

  it('refresh가 401이어도 그 사이 다른 탭이 새 토큰을 저장했으면 지우지 않고 저장값으로 재시도한다', async () => {
    handler = (url, n) => {
      if (url === '/api/v1/auth/refresh') {
        tokenStore.set({ accessToken: 'tab2-access', refreshToken: 'tab2-refresh' })
        return json(401, { code: 'INVALID_REFRESH_TOKEN' })
      }
      return n === 1 ? json(401, { code: 'UNAUTHORIZED' }) : json(200, { ok: true })
    }

    await expect(request('/users/me', { auth: true })).resolves.toEqual({ ok: true })

    expect(calls.map((c) => c.url)).toEqual(['/api/v1/users/me', '/api/v1/auth/refresh', '/api/v1/users/me'])
    expect(calls[2].auth).toBe('Bearer tab2-access')
    expect(tokenStore.get()).toEqual({ accessToken: 'tab2-access', refreshToken: 'tab2-refresh' })
  })

  it('refresh가 401이면 잠시 기다려 다시 확인하고, 그 사이 다른 탭이 저장한 토큰으로 재시도한다', async () => {
    handler = (url, n) => {
      if (url === '/api/v1/auth/refresh') {
        setTimeout(() => tokenStore.set({ accessToken: 'tab2-access', refreshToken: 'tab2-refresh' }), 100)
        return json(401, { code: 'INVALID_REFRESH_TOKEN' })
      }
      return n === 1 ? json(401, { code: 'UNAUTHORIZED' }) : json(200, { ok: true })
    }

    await expect(request('/users/me', { auth: true })).resolves.toEqual({ ok: true })

    expect(calls[2].auth).toBe('Bearer tab2-access')
    expect(tokenStore.get()).toEqual({ accessToken: 'tab2-access', refreshToken: 'tab2-refresh' })
  })

  it.each([429, 500, 503])('refresh가 %i이면 토큰을 남기고 그 오류를 던지며, 복구 뒤 같은 세션으로 이어진다', async (status) => {
    let down = true
    handler = (url) => {
      if (url === '/api/v1/auth/refresh') {
        return down ? json(status, { code: 'AUTH_UNAVAILABLE' }) : json(200, { accessToken: 'new-access', refreshToken: 'new-refresh' })
      }
      return calls[calls.length - 1].auth === 'Bearer new-access' ? json(200, { ok: true }) : json(401, { code: 'UNAUTHORIZED' })
    }

    await expect(request('/users/me', { auth: true })).rejects.toMatchObject({ status })
    expect(tokenStore.get()).toEqual({ accessToken: 'old-access', refreshToken: 'old-refresh' })

    down = false
    await expect(request('/users/me', { auth: true })).resolves.toEqual({ ok: true })
    expect(tokenStore.get()).toEqual({ accessToken: 'new-access', refreshToken: 'new-refresh' })
  })

  it('refresh가 400이면 저장된 토큰이 깨진 것이라 지운다', async () => {
    handler = (url) => (url === '/api/v1/auth/refresh' ? json(400, { code: 'INVALID_REQUEST' }) : json(401, { code: 'UNAUTHORIZED' }))

    await expect(request('/users/me', { auth: true })).rejects.toMatchObject({ status: 401 })
    expect(tokenStore.get()).toBeNull()
  })

  it('refresh 요청이 네트워크 오류면 토큰을 남긴다', async () => {
    handler = (url) => {
      if (url === '/api/v1/auth/refresh') throw new TypeError('network')
      return json(401, { code: 'UNAUTHORIZED' })
    }

    await expect(request('/users/me', { auth: true })).rejects.toBeInstanceOf(TypeError)
    expect(tokenStore.get()).toEqual({ accessToken: 'old-access', refreshToken: 'old-refresh' })
  })

  it('auth가 아닌 요청은 401이어도 refresh하지 않는다', async () => {
    handler = () => json(401, { code: 'INVALID_CREDENTIALS' })
    await expect(request('/auth/login', { method: 'POST', body: {} })).rejects.toBeInstanceOf(ApiError)
    expect(calls).toHaveLength(1)
  })

  it('에러 응답의 부가 필드를 problem으로 노출한다', async () => {
    handler = () => json(409, { code: 'SEAT_ALREADY_HELD', seatIds: [7] })
    await expect(request('/x', { auth: true })).rejects.toMatchObject({ code: 'SEAT_ALREADY_HELD', problem: { seatIds: [7] } })
  })
})

describe('request: 타임아웃', () => {
  beforeEach(() => {
    vi.stubGlobal('localStorage', memoryStorage())
    // 응답하지 않는 서버. 끊기 전에는 끝나지 않는다
    vi.stubGlobal(
      'fetch',
      vi.fn(
        (_url: string, init?: RequestInit) =>
          new Promise<Response>((_resolve, reject) => init?.signal?.addEventListener('abort', () => reject(init.signal?.reason))),
      ),
    )
  })
  afterEach(() => vi.unstubAllGlobals())

  it('timeoutMs가 지나면 TimeoutError로 끊는다', async () => {
    await expect(request('/x', { timeoutMs: 10 })).rejects.toMatchObject({ name: 'TimeoutError' })
  })

  it('timeoutMs가 없으면 signal을 걸지 않는다', () => {
    void request('/x', { method: 'POST' })
    expect(vi.mocked(fetch).mock.calls[0][1]?.signal).toBeUndefined()
  })
})
