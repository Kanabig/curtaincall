import { describe, expect, it } from 'vitest'
import type { UserInfo } from './api/types'
import { watchUser } from './userSync'

const me = { id: 1, nickname: 'guest' } as unknown as UserInfo
const tick = () => new Promise((r) => setTimeout(r, 0))

function setup(initialToken: boolean, delayMs = 0) {
  let token = initialToken
  let listener: (() => void) | null = null
  const state = { user: null as UserInfo | null, loading: initialToken, fetches: 0 }
  const stop = watchUser({
    hasToken: () => token,
    fetchMe: async () => {
      state.fetches++
      if (delayMs) await new Promise((r) => setTimeout(r, delayMs))
      return me
    },
    onTokenChange: (l) => {
      listener = l
      return () => {
        listener = null
      }
    },
    setUser: (u) => {
      state.user = u
    },
    setLoading: (v) => {
      state.loading = v
    },
  })
  return {
    state,
    stop,
    setToken(v: boolean) {
      token = v
      listener?.()
    },
    hasListener: () => listener !== null,
  }
}

describe('watchUser', () => {
  it('마운트 때 토큰이 있으면 사용자를 받는다', async () => {
    const t = setup(true)
    await tick()
    expect(t.state.user).toBe(me)
    expect(t.state.loading).toBe(false)
  })

  it('마운트 뒤에 토큰이 생기면(참가) 사용자를 받는다', async () => {
    const t = setup(false)
    await tick()
    expect(t.state.user).toBeNull()
    t.setToken(true)
    expect(t.state.loading).toBe(true)
    await tick()
    expect(t.state.user).toBe(me)
    expect(t.state.loading).toBe(false)
  })

  it('이미 받은 뒤 토큰이 갱신돼도 다시 받지 않는다', async () => {
    const t = setup(true)
    await tick()
    t.setToken(true)
    await tick()
    expect(t.state.fetches).toBe(1)
  })

  it('토큰이 지워지면 사용자를 비우고, 다시 생기면 받는다', async () => {
    const t = setup(true)
    await tick()
    t.setToken(false)
    expect(t.state.user).toBeNull()
    t.setToken(true)
    await tick()
    expect(t.state.user).toBe(me)
    expect(t.state.fetches).toBe(2)
  })

  it('응답이 오기 전에 토큰이 지워지면 늦은 응답을 버린다', async () => {
    const t = setup(true, 20)
    t.setToken(false)
    await new Promise((r) => setTimeout(r, 40))
    expect(t.state.user).toBeNull()
    expect(t.state.loading).toBe(false)
  })

  it('해제하면 구독을 끊고 늦은 응답을 반영하지 않는다', async () => {
    const t = setup(true)
    t.stop()
    await tick()
    expect(t.hasListener()).toBe(false)
    expect(t.state.user).toBeNull()
  })
})
