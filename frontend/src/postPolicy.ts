import type { OrderStatus } from './api/types'
import { isTransient, withRetry } from './readPolicy'

// 점유·주문·결제 POST의 응답 대기 상한. gateway 응답 타임아웃(5s)보다 길다
export const POST_TIMEOUT_MS = 8000
const RETRY_DELAYS = [500]

/** 결과를 모르면 같은 요청을 한 번 더 보낸다. 점유는 같은 좌석, 주문은 같은 멱등 키라 두 번 처리되지 않는다 */
export const sendAgain = <T>(send: () => Promise<T>) => withRetry(send, RETRY_DELAYS)

/** 결제는 결과를 모르면 주문 상태부터 본다. 아직 결제 전일 때만 같은 키로 다시 보낸다 */
export async function startPaymentChecked(start: () => Promise<unknown>, status: () => Promise<OrderStatus>): Promise<void> {
  try {
    await start()
  } catch (e) {
    if (!isTransient(e)) throw e
    if ((await status()) !== 'PENDING_PAYMENT') return
    try {
      await start()
    } catch (again) {
      if (!isTransient(again) || (await status()) === 'PENDING_PAYMENT') throw again
    }
  }
}

/** 고른 좌석 중 남이 가져간 것. 점유 결과를 모르는 좌석은 내 점유일 수 있어 뺀다 */
export const lostSeats = (selected: readonly number[], taken: ReadonlySet<number>, unresolved: readonly number[]) =>
  selected.filter((id) => taken.has(id) && !unresolved.includes(id))
