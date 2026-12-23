import { ApiError } from '../api/client'
import { PRACTICE_PATHS } from './orderMessages'

export interface ReleaseFailure {
  /** 점유가 서버에 남아 있어 화면도 유지한다 */
  keepHold: boolean
  showError: boolean
  /** 결제 중이면 결과를 볼 주문 화면 */
  to: string | null
}

export function releaseFailure(e: unknown, orderId: string | null): ReleaseFailure {
  const code = e instanceof ApiError ? e.code : null
  // 이미 만료·해제된 점유(404)는 풀린 것과 같다
  if (code === 'HOLD_NOT_FOUND') return { keepHold: false, showError: false, to: null }
  const paying = code === 'HOLD_PAYMENT_IN_PROGRESS'
  return { keepHold: paying, showError: true, to: paying && orderId ? PRACTICE_PATHS.order(orderId) : null }
}
