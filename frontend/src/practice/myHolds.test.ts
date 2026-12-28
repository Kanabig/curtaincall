import { afterEach, describe, expect, it, vi } from 'vitest'
import type { MyHold } from '../api/types'
import { checkoutRestore, ensureEntry, pickHold, sameSeats } from './myHolds'

const NOW = Date.parse('2026-01-01T00:00:00Z')
const at = (sec: number) => new Date(NOW + sec * 1000).toISOString()
const hold = (holdId: string, sec: number, more: Partial<MyHold> = {}): MyHold => ({ holdId, seatIds: [1], expiresAt: at(sec), orderId: null, paying: false, ...more })

describe('pickHold', () => {
  it('만료되지 않은 것 중 가장 늦게 끝나는 점유를 고른다', () => {
    expect(pickHold([hold('a', 10), hold('b', 20), hold('c', -1)], NOW)?.holdId).toBe('b')
  })
  it('남은 점유가 없으면 null이다', () => {
    expect(pickHold([], NOW)).toBeNull()
    expect(pickHold([hold('a', -1, { paying: true, orderId: 'o' })], NOW)).toBeNull()
  })
})

describe('checkoutRestore', () => {
  it('결제 중이면 만료 시각이 지났어도 주문으로 보낸다', () => {
    expect(checkoutRestore([hold('a', 20), hold('b', -1, { paying: true, orderId: 'ord_1' })], NOW)).toEqual({ kind: 'order', orderId: 'ord_1' })
  })
  it('결제 전 점유는 주문이 있어도 결제 화면에서 잇는다', () => {
    expect(checkoutRestore([hold('a', 20, { orderId: 'ord_1' })], NOW)).toMatchObject({ kind: 'hold', hold: { holdId: 'a' } })
  })
  it('점유가 없으면 none이다', () => {
    expect(checkoutRestore([], NOW)).toEqual({ kind: 'none' })
  })
})

describe('ensureEntry', () => {
  const emptyStorage = () => {
    const m = new Map<string, string>()
    vi.stubGlobal('sessionStorage', { getItem: (k: string) => m.get(k) ?? null, setItem: (k: string, v: string) => void m.set(k, v), removeItem: (k: string) => void m.delete(k) })
  }
  afterEach(() => vi.unstubAllGlobals())
  const expiresAt = new Date(Date.now() + 60_000).toISOString()

  it('새 탭처럼 토큰이 없고 입장 상태면 받아서 보관한다', async () => {
    emptyStorage()
    const status = vi.fn().mockResolvedValue({ status: 'ADMITTED', entryToken: 't', expiresAt })
    expect(await ensureEntry('7', status)).toMatchObject({ token: 't' })
    expect(await ensureEntry('7', status)).toMatchObject({ token: 't' })
    expect(status).toHaveBeenCalledTimes(1)
  })
  it('입장 상태가 아니거나 조회에 실패하면 null이다', async () => {
    emptyStorage()
    expect(await ensureEntry('7', () => Promise.resolve({ status: 'EXPIRED' }))).toBeNull()
    expect(await ensureEntry('7', () => Promise.reject(new Error('x')))).toBeNull()
  })
})

it('sameSeats는 순서와 상관없이 비교한다', () => {
  expect(sameSeats([2, 1], [1, 2])).toBe(true)
  expect(sameSeats([1], [1, 2])).toBe(false)
})
