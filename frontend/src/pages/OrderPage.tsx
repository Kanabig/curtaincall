import { useEffect, useState } from 'react'
import { useParams } from 'react-router-dom'
import { api } from '../api'
import { ApiError } from '../api/client'
import type { OrderDetail } from '../api/types'
import { useAuth } from '../auth'
import { entryTokens } from '../entryToken'
import { won } from '../format'
import { ErrorPanel, LoginRequired, ResultPanel } from '../components/ResultPanel'
import { useSeats, useShow } from '../showInfo'
import { deadlineLabel, seatSummary, shortWhen } from '../ticket'
import { practiceStore } from '../practice'
import { holdStore } from '../holdStore'
import { isTerminal, orderDetailText } from '../orderFlow'

const POLL_MS = 1500

export default function OrderPage() {
  const { orderId = '' } = useParams()
  const { user, loading } = useAuth()
  const [order, setOrder] = useState<OrderDetail | null>(null)
  const [error, setError] = useState<unknown>(null)
  const [attempt, setAttempt] = useState(0)

  // 주문 ID는 주소에 있어 새로고침해도 같은 주문의 상태를 이어서 본다
  useEffect(() => {
    if (loading || !user) return
    let stopped = false
    let timer: ReturnType<typeof setTimeout> | undefined
    const poll = async () => {
      try {
        const o = await api.order(orderId)
        if (stopped) return
        setOrder(o)
        setError(null)
        if (isTerminal(o.status)) {
          holdStore.set(String(o.sessionId), null)
          if (o.status === 'CONFIRMED') entryTokens.clear(String(o.sessionId))
          return
        }
      } catch (e) {
        if (stopped) return
        setError(e)
        // 404 등 4xx는 재시도해도 같다. 5xx·네트워크 오류는 계속 폴링한다
        if (e instanceof ApiError && e.status < 500 && e.status !== 401) return
      }
      timer = setTimeout(() => void poll(), POLL_MS)
    }
    void poll()
    return () => {
      stopped = true
      clearTimeout(timer)
    }
  }, [orderId, loading, user, attempt])

  const show = useShow(order?.sessionId)
  const seats = useSeats(order?.sessionId, order?.seatIds ?? [])

  if (!loading && !user) return <LoginRequired />
  if (error && !order) return <ErrorPanel error={error} onRetry={() => { setError(null); setAttempt(attempt + 1) }} />
  if (!order) return <p role="status">주문 상태를 불러오는 중</p>

  const again = { label: '좌석 다시 고르기', to: `/sessions/${order.sessionId}/seats` }
  const toShow = show ? { label: '공연 정보로', to: `/performances/${show.performance.id}` } : { label: '공연 목록으로', to: '/performances' }
  const info = show
    ? `${show.performance.name} · ${shortWhen(show.session.startAt)}${seats?.length ? ` · ${seatSummary(seats)}` : ''} · ${won(order.amount)}`
    : `${order.seatIds.length}석 · ${won(order.amount)}`
  const toList = { label: '예매 내역 보기', to: '/reservations' }
  const rec = practiceStore.forSession(user?.id, order.sessionId)
  const toHome = rec ? { label: '연습 결과 보기', to: `/practice/${rec.practiceId}` } : { label: '홈으로', to: '/' }

  switch (order.status) {
    case 'PENDING_PAYMENT':
      return <ResultPanel mark="…" title="결제를 시작하지 않았어요" desc="결제 화면에서 결제를 이어서 진행해 주세요." info={info} primary={{ label: '결제 화면으로', to: `/sessions/${order.sessionId}/checkout` }} secondary={toHome} />
    case 'PAYMENT_REQUESTED':
      return <ResultPanel role="status" mark="…" title="결제를 확인하고 있어요" desc={'보통 몇 초면 끝나요.\n결제가 끝나면 예매 내역에 나와요.'} info={info} primary={toList} secondary={toHome} />
    case 'CONFIRMED':
      return (
        <ResultPanel
          role="status"
          tone="green"
          mark="✓"
          title="예매가 완료되었어요"
          desc={show ? `${deadlineLabel(show.session.startAt)}까지 취소하면 전액 환불돼요.\n확인 메일도 보냈어요.` : '확인 메일도 보냈어요.'}
          info={info}
          primary={toList}
          secondary={toHome}
        />
      )
    case 'FAILED': {
      const reason = orderDetailText(order.status, order.failureCode)
      return <ResultPanel role="alert" tone="red" mark="!" title="결제가 완료되지 않았어요" desc={'잡아 둔 좌석이 풀렸어요.\n결제된 금액은 없어요.'} info={reason} primary={again} secondary={toShow} />
    }
    case 'REFUNDING':
    case 'REFUNDED':
      return (
        <ResultPanel
          role="alert"
          tone="red"
          mark="↺"
          title="결제가 취소되었어요"
          desc={'결제하는 사이 고른 좌석 일부가 다른 분께 넘어가\n예매를 확정하지 못했어요.\n결제 금액은 전액 환불되고, 끝나면 메일로 알려 드려요.'}
          primary={again}
          secondary={toShow}
        />
      )
    case 'EXPIRED':
      return <ResultPanel role="alert" tone="red" mark="!" title="좌석 점유 시간이 지났어요" desc={'고른 좌석을 5분 안에 결제하지 않아 좌석이 풀렸어요.\n결제된 금액은 없어요.'} primary={again} secondary={toShow} />
  }
}
