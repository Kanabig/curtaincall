import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, buildListQuery } from './index'

describe('buildListQuery', () => {
  it('빈 값은 빼고 page·size를 붙인다', () => {
    const q = new URLSearchParams(buildListQuery({ keyword: ' 캣츠 ', genre: [''], state: 'ONGOING', page: 2 }))
    expect(q.get('keyword')).toBe('캣츠')
    expect(q.has('genre')).toBe(false)
    expect(q.get('state')).toBe('ONGOING')
    expect(q.get('page')).toBe('2')
    expect(q.get('size')).toBe('20')
  })

  it('여러 값은 같은 이름을 반복한다', () => {
    const q = new URLSearchParams(buildListQuery({ genre: ['연극', '뮤지컬'], saleState: ['ON_SALE'] }))
    expect(q.getAll('genre')).toEqual(['연극', '뮤지컬'])
    expect(q.getAll('saleState')).toEqual(['ON_SALE'])
  })
})

describe('api.practice', () => {
  const calls: { url: string; method?: string; body?: string }[] = []
  beforeEach(() => {
    calls.length = 0
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        calls.push({ url, method: init?.method, body: init?.body as string | undefined })
        return new Response(init?.method === 'DELETE' ? null : '{"ok":true}', { status: init?.method === 'DELETE' ? 204 : 200 })
      }),
    )
  })
  afterEach(() => vi.unstubAllGlobals())

  it('시작은 공연 ID와 설정을 한 본문으로 보낸다', async () => {
    await api.practice.start(3, { bots: 100, seats: 200, countdownSeconds: 30, reaction: 'FAST' })
    expect(calls[0]).toMatchObject({ url: '/api/v1/practice', method: 'POST' })
    expect(JSON.parse(calls[0].body!)).toEqual({ performanceId: 3, bots: 100, seats: 200, countdownSeconds: 30, reaction: 'FAST' })
  })
  it('설정·결과 조회와 종료 경로', async () => {
    await api.practice.config()
    await api.practice.result('p-1')
    await api.practice.stop('p-1')
    expect(calls.map((c) => `${c.method ?? 'GET'} ${c.url}`)).toEqual([
      'GET /api/v1/practice/config',
      'GET /api/v1/practice/p-1',
      'DELETE /api/v1/practice/p-1',
    ])
  })
})
