import type { MyHold, QueueEntry } from '../api/types'
import { entryTokens } from '../entryToken'
import { holdStore } from '../holdStore'
import { checkoutStore } from '../orderFlow'
import { serverNow } from '../serverClock'

const alive = (h: MyHold, now: number) => Date.parse(h.expiresAt) > now

/** 좌석 화면에 보여 줄 점유 하나. 점유가 여러 개면 가장 늦게 끝나는 것을 고른다 */
export function pickHold(holds: readonly MyHold[], now = serverNow()): MyHold | null {
  return holds.filter((h) => alive(h, now)).sort((a, b) => Date.parse(b.expiresAt) - Date.parse(a.expiresAt))[0] ?? null
}

export type CheckoutRestore = { kind: 'order'; orderId: string } | { kind: 'hold'; hold: MyHold } | { kind: 'none' }

/** 이 탭의 입장 토큰. 새 탭처럼 없으면 입장 상태인지 물어 다시 받는다. 입장 상태가 아니거나 묻지 못하면 null */
export async function ensureEntry(sessionId: string, status: () => Promise<QueueEntry>) {
  const stored = entryTokens.get(sessionId)
  if (stored) return stored
  const entry = await status().catch(() => null)
  if (entry?.status !== 'ADMITTED') return null
  entryTokens.set(sessionId, entry.entryToken, entry.expiresAt)
  return { token: entry.entryToken, expiresAt: Date.parse(entry.expiresAt) }
}

/** 결제가 진행 중이라 주문 화면에서 결과를 봐야 하는 주문 */
export const payingOrder = (holds: readonly MyHold[]) => holds.find((h) => h.paying && h.orderId)?.orderId ?? null

/** 저장된 점유 없이 결제 화면에 들어왔을 때 갈 곳. 결제 중인 주문이 있으면 그쪽이 먼저다 */
export function checkoutRestore(holds: readonly MyHold[], now = serverNow()): CheckoutRestore {
  const orderId = payingOrder(holds)
  if (orderId) return { kind: 'order', orderId }
  const hold = pickHold(holds, now)
  return hold ? { kind: 'hold', hold } : { kind: 'none' }
}

/** 되찾은 점유를 이 탭에 보관한다. 이미 만든 주문이 있으면 그 주문으로 결제를 잇는다 */
export function rememberHold(sessionId: string, h: MyHold) {
  holdStore.set(sessionId, { holdId: h.holdId, seatIds: h.seatIds, expiresAt: h.expiresAt })
  if (h.orderId) checkoutStore.set(h.holdId, h.orderId)
}

export const sameSeats = (a: readonly number[], b: readonly number[]) => a.length === b.length && a.every((id) => b.includes(id))

export const RESTORED_NOTICE = '점유해 둔 좌석을 불러왔어요. 다른 좌석을 고르려면 먼저 점유를 해제해 주세요.'
