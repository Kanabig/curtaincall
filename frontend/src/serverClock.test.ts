import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { request } from './api/client'
import { entryTokens } from './entryToken'
import { holdStore } from './holdStore'
import { pickHold } from './practice/myHolds'
import { resetServerClock, sampleServerDate, serverNow } from './serverClock'

const SERVER = Date.parse('2026-01-01T00:00:00Z')
const headers = (at: number, more: Record<string, string> = {}) => new Headers({ Date: new Date(at).toUTCString(), ...more })
/** 브라우저 시계를 서버보다 sec초 옮긴다 */
const skew = (sec: number) => vi.setSystemTime(SERVER + sec * 1000)
const offsetNow = () => serverNow() - Date.now()

function memoryStorage() {
  const m = new Map<string, string>()
  return {
    getItem: (k: string) => m.get(k) ?? null,
    setItem: (k: string, v: string) => void m.set(k, v),
    removeItem: (k: string) => void m.delete(k),
  }
}

beforeEach(() => {
  vi.useFakeTimers()
  vi.stubGlobal('sessionStorage', memoryStorage())
  vi.stubGlobal('localStorage', memoryStorage())
  resetServerClock()
})
afterEach(() => {
  vi.useRealTimers()
  vi.unstubAllGlobals()
})

describe.each([30, -30, 200])('브라우저 시계가 %i초 어긋난 경우', (sec) => {
  beforeEach(() => {
    skew(sec)
    sampleServerDate(headers(SERVER), Date.now(), Date.now())
  })
  const at = (s: number) => new Date(SERVER + s * 1000).toISOString()

  it('서버 시각 기준으로 본다', () => {
    expect(Math.abs(serverNow() - SERVER)).toBeLessThanOrEqual(1000)
  })
  it('점유와 입장 토큰은 서버에서 끝나는 때에 끝난다', () => {
    holdStore.set('1', { holdId: 'h', seatIds: [1], expiresAt: at(20) })
    entryTokens.set('1', 't', at(180))
    expect(holdStore.get('1')).not.toBeNull()
    expect(entryTokens.get('1')).not.toBeNull()
    expect(pickHold([{ holdId: 'h', seatIds: [1], expiresAt: at(20), orderId: null, paying: false }])).not.toBeNull()
    vi.advanceTimersByTime(22_000)
    expect(holdStore.get('1')).toBeNull()
    vi.advanceTimersByTime(160_000)
    expect(entryTokens.get('1')).toBeNull()
  })
  it('새로고침해도 시차를 잃지 않는다', () => {
    const before = offsetNow()
    resetServerClock()
    expect(offsetNow()).toBe(before)
  })
})

describe('sampleServerDate', () => {
  beforeEach(() => skew(30))

  it('Date가 없거나 캐시할 수 있는 응답이면 시차를 바꾸지 않는다', () => {
    sampleServerDate(new Headers(), Date.now(), Date.now())
    sampleServerDate(headers(SERVER, { 'Cache-Control': 'max-age=60, public' }), Date.now(), Date.now())
    sampleServerDate(headers(SERVER, { Age: '3' }), Date.now(), Date.now())
    expect(offsetNow()).toBe(0)
  })
  it('표본이 겹치면 범위를 좁힌다', () => {
    // 서버 시각 0.9초에 찍힌 Date는 0초로 온다
    sampleServerDate(headers(SERVER), Date.now(), Date.now())
    expect(offsetNow()).toBe(-29_500)
    vi.advanceTimersByTime(1_100)
    sampleServerDate(headers(SERVER + 1000), Date.now(), Date.now())
    expect(offsetNow()).toBe(-29_550)
  })
  it('브라우저 시계가 바뀌면 새로 잡는다', () => {
    sampleServerDate(headers(SERVER), Date.now(), Date.now())
    skew(0)
    sampleServerDate(headers(SERVER), Date.now(), Date.now())
    expect(offsetNow()).toBe(500)
  })
  it('request는 오류 응답의 Date도 쓴다', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => new Response('{}', { status: 409, headers: headers(SERVER) })))
    await expect(request('/x')).rejects.toMatchObject({ status: 409 })
    expect(offsetNow()).toBe(-29_500)
  })
})
