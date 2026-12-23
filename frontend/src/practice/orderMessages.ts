import type { OrderStatus } from '../api/types'
import type { PanelTone } from '../components/ResultPanel'
import { orderDetailText } from '../orderFlow'
import { seatPath } from './paths'

export const PRACTICE_PATHS = {
  entry: '/',
  round: '/round',
  result: '/result',
  seats: seatPath,
  checkout: (sessionId: string | number) => `/sessions/${sessionId}/checkout`,
  order: (orderId: string) => `/orders/${orderId}`,
}

export const PRACTICE_NOTE = '연습 사이트라 실제 결제나 환불은 일어나지 않아요.'

export interface Action { label: string; to: string }
export interface OrderPanel {
  tone: PanelTone
  mark: string
  title: string
  desc: string
  info?: string
  role: 'status' | 'alert'
  primary: Action
  secondary: Action
}

export const EXPIRED_PANEL_DESC = '정해진 시간 안에 결제하지 않아 좌석이 풀렸어요.\n결제된 금액은 없어요.'

/** 주문 상태별 결과 화면. 좌석을 잃어 환불되는 경우(REFUNDING·REFUNDED)는 이유를 먼저 말한다 */
export function orderPanel(status: OrderStatus, sessionId: number | string, info: string, failureCode?: string | null): OrderPanel {
  const again = { label: '좌석 다시 고르기', to: PRACTICE_PATHS.seats(sessionId) }
  const toRound = { label: '라운드로', to: PRACTICE_PATHS.round }
  const toResult = { label: '라운드 결과 보기', to: PRACTICE_PATHS.result }
  switch (status) {
    case 'PENDING_PAYMENT':
      return { tone: 'orange', mark: '…', role: 'status', title: '결제를 시작하지 않았어요', desc: '결제 화면에서 결제를 이어서 진행해 주세요.', info, primary: { label: '결제 화면으로', to: PRACTICE_PATHS.checkout(sessionId) }, secondary: toRound }
    case 'PAYMENT_REQUESTED':
      return { tone: 'orange', mark: '…', role: 'status', title: '결제를 확인하고 있어요', desc: '보통 몇 초면 끝나요.\n결과가 나오면 이 화면이 바뀌어요.', info, primary: toResult, secondary: toRound }
    case 'CONFIRMED':
      return { tone: 'green', mark: '✓', role: 'status', title: '좌석을 확정했어요', desc: `${PRACTICE_NOTE}\n라운드가 끝나면 결과에서 내 기록을 볼 수 있어요.`, info, primary: toResult, secondary: toRound }
    case 'FAILED':
      // 응답을 받지 못하고 포기한 주문은 승인됐을 수 있어 결제된 금액이 없다고 말하지 않는다
      if (failureCode === 'PAYMENT_TIMEOUT') {
        return { tone: 'red', mark: '!', role: 'alert', title: '결제 결과를 확인하지 못했어요', desc: '잡아 둔 좌석이 풀렸어요.\n결제가 승인됐다면 자동으로 환불돼요.', primary: again, secondary: toRound }
      }
      return { tone: 'red', mark: '!', role: 'alert', title: '결제가 완료되지 않았어요', desc: '잡아 둔 좌석이 풀렸어요.\n결제된 금액은 없어요.', info: orderDetailText(status, failureCode), primary: again, secondary: toRound }
    case 'REFUNDING':
      return { tone: 'red', mark: '↺', role: 'alert', title: '좌석을 잃어 환불하고 있어요', desc: '결제가 승인되는 동안 점유 시간이 끝나 다른 참가자가 그 좌석을 가져갔어요.\n좌석을 확정하지 못해 결제 금액을 환불하는 중이에요.', info, primary: again, secondary: toRound }
    case 'REFUNDED':
      return { tone: 'red', mark: '↺', role: 'alert', title: '좌석을 잃어 환불됐어요', desc: '결제가 승인되는 동안 점유 시간이 끝나 다른 참가자가 그 좌석을 가져갔어요.\n좌석을 확정하지 못해 결제 금액을 전액 환불했어요.', info, primary: again, secondary: toRound }
    case 'REFUND_FAILED':
      return { tone: 'red', mark: '!', role: 'alert', title: '환불을 마치지 못했어요', desc: `좌석을 확정하지 못했는데 환불이 처리되지 않았어요.\n${PRACTICE_NOTE}`, info, primary: again, secondary: toRound }
    case 'EXPIRED':
      return { tone: 'red', mark: '!', role: 'alert', title: '좌석 점유 시간이 지났어요', desc: EXPIRED_PANEL_DESC, primary: again, secondary: toRound }
  }
}

export const LATE_PAY_NOTICE = '남은 시간이 짧아요. 승인되기 전에 점유 시간이 끝나고 다른 참가자가 좌석을 잡으면 환불돼요.'
export const LATE_PANEL = { title: '결제를 시작할 수 없어요', desc: '좌석 점유 시간이 거의 남지 않았어요.\n좌석을 다시 골라 주세요.' }
