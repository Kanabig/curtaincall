import type { OrderStatus, UserInfo } from './api/types'

export type Redirect = { to: string; state?: { from: string } }

/** 관리 화면을 열 수 없으면 보낼 곳. 열 수 있으면 null */
export function adminRedirect(user: UserInfo | null, here: { pathname: string; search: string }): Redirect | null {
  if (!user) return { to: '/login', state: { from: `${here.pathname}${here.search}` } }
  return user.role === 'ADMIN' ? null : { to: '/' }
}

/** 점유가 끝난 뒤 주문 상태를 다시 보고 어디로 갈지 정한다. 결제 전이면 만료 화면 */
export function afterHoldEnds(status: OrderStatus, orderId: string): { expired: true } | { to: string } {
  return status === 'PENDING_PAYMENT' ? { expired: true } : { to: `/orders/${orderId}` }
}
