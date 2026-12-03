import { useEffect, useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { api } from '../api'
import { ApiError, errorMessage } from '../api/client'
import type { OrderDetail } from '../api/types'
import { useAuth } from '../auth'
import { LoginRequired, ResultPanel } from '../components/ResultPanel'
import { Button } from '../components/ui'
import { entryTokens } from '../entryToken'
import { won } from '../format'
import { holdStore } from '../holdStore'
import { afterHoldEnds } from '../pageRules'
import { TEST_CARDS, checkoutStore, idempotency } from '../orderFlow'
import { formatCountdown, remainingSeconds } from '../seatGrid'
import { useSeats, useShow } from '../showInfo'
import { deadlineLabel, seatLabel, shortWhen } from '../ticket'

/** 점유가 이만큼도 안 남았으면 결제를 시작하지 않는다(서버는 HOLD_EXPIRING으로 막는다) */
const MIN_PAY_SECONDS = 30

export default function CheckoutPage() {
  const { sessionId = '' } = useParams()
  const { user, loading } = useAuth()
  const navigate = useNavigate()
  const [hold] = useState(() => holdStore.get(sessionId))
  const [order, setOrder] = useState<OrderDetail | null>(null)
  const [token, setToken] = useState<string>(TEST_CARDS[0].token)
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const [expired, setExpired] = useState(false)
  const [now, setNow] = useState(() => Date.now())
  const show = useShow(sessionId)
  const seats = useSeats(sessionId, hold?.seatIds ?? [])

  useEffect(() => {
    const t = setInterval(() => setNow(Date.now()), 1000)
    return () => clearInterval(t)
  }, [])

  const left = hold ? remainingSeconds(Date.parse(hold.expiresAt), now) : 0
  const tooLate = left < MIN_PAY_SECONDS

  // 점유당 주문은 하나다. 새로고침해도 같은 Idempotency-Key·주문 ID를 쓴다.
  // 시간이 모자라면 주문을 새로 만들지 않는다
  useEffect(() => {
    if (loading || !user || !hold || tooLate) return
    let stale = false
    const entry = entryTokens.get(sessionId)
    ;(async () => {
      let orderId = checkoutStore.get(hold.holdId)
      if (!orderId) {
        if (!entry) throw new ApiError(403, { code: 'ENTRY_TOKEN_INVALID' })
        const created = await api.createOrder(hold.holdId, entry.token, idempotency.keyFor(`order:${hold.holdId}`))
        orderId = created.orderId
        checkoutStore.set(hold.holdId, orderId)
      }
      const detail = await api.order(orderId)
      if (stale) return
      if (detail.status !== 'PENDING_PAYMENT') navigate(`/orders/${orderId}`, { replace: true })
      else setOrder(detail)
    })().catch((e) => !stale && setError(errorMessage(e)))
    return () => {
      stale = true
    }
  }, [loading, user, hold, sessionId, navigate, tooLate])

  // 주문을 만든 뒤 점유가 끝나면 주문을 다시 확인한다. 결제 전이면 만료 화면, 아니면 진행 화면으로 보낸다
  const orderId = order?.orderId
  useEffect(() => {
    if (!orderId || left > 0 || busy) return
    let stale = false
    api
      .order(orderId)
      .then((d) => {
        if (stale) return
        const next = afterHoldEnds(d.status, orderId)
        if ('expired' in next) setExpired(true)
        else navigate(next.to, { replace: true })
      })
      .catch((e) => !stale && setError(errorMessage(e)))
    return () => {
      stale = true
    }
  }, [orderId, left, busy, navigate])

  const pay = async () => {
    if (!order) return
    const entry = entryTokens.get(sessionId)
    if (!entry) return setError(errorMessage(new ApiError(403, { code: 'ENTRY_TOKEN_INVALID' })))
    setBusy(true)
    setError(null)
    try {
      await api.startPayment(order.orderId, token, entry.token, idempotency.keyFor(`pay:${order.orderId}`))
      navigate(`/orders/${order.orderId}`)
    } catch (e) {
      // 이미 시작된 결제(ORDER_NOT_PAYABLE)는 진행 화면에서 상태를 이어서 본다
      if (e instanceof ApiError && e.code === 'ORDER_NOT_PAYABLE') navigate(`/orders/${order.orderId}`)
      else setError(errorMessage(e))
    } finally {
      setBusy(false)
    }
  }

  if (!loading && !user) return <LoginRequired />
  const again = { label: '좌석 다시 고르기', to: `/sessions/${sessionId}/seats` }
  const toShow = show ? { label: '공연 정보로', to: `/performances/${show.performance.id}` } : { label: '공연 목록으로', to: '/performances' }
  if (!hold || expired) {
    return (
      <ResultPanel
        role="alert"
        tone="red"
        mark="!"
        title="좌석 점유 시간이 지났어요"
        desc={'고른 좌석을 5분 안에 결제하지 않아 좌석이 풀렸어요.\n결제된 금액은 없어요.'}
        primary={again}
        secondary={toShow}
      />
    )
  }
  if (tooLate && !order) {
    return (
      <ResultPanel
        role="alert"
        tone="red"
        mark="!"
        title={left <= 0 ? '좌석 점유 시간이 지났어요' : '결제를 시작할 수 없어요'}
        desc={left <= 0 ? '고른 좌석을 5분 안에 결제하지 않아 좌석이 풀렸어요.\n결제된 금액은 없어요.' : '좌석 점유 시간이 30초도 남지 않았어요.\n좌석을 다시 골라 주세요.'}
        primary={again}
        secondary={toShow}
      />
    )
  }

  const entryLeft = remainingSeconds(entryTokens.get(sessionId)?.expiresAt ?? 0, now)
  const perf = show?.performance
  const startAt = show?.session.startAt
  const meta = [perf?.genre, perf?.runtime, perf?.age].filter(Boolean).join(' · ')
  const payable = !!order && !busy && !tooLate

  return (
    <div className="checkout">
      <div className="page-head">
        <Link to={`/sessions/${sessionId}/seats`}>← 좌석 선택</Link>
        <h1>주문 확인</h1>
        <span className={`pill ${left < 60 ? 'pill-danger' : ''}`} role="timer" aria-label="좌석 점유 남은 시간">좌석 점유 {formatCountdown(left)}</span>
      </div>
      {error && <p role="alert" className="error">{error}</p>}
      <div className="checkout-body">
        <div className="checkout-main">
          <section className="card show-card">
            {perf?.poster ? <img src={perf.poster} alt="" /> : <div className="poster-fallback" aria-hidden="true" />}
            <div>
              {meta && <span className="hint">{meta}</span>}
              <strong>{perf?.name ?? '공연 정보를 불러오는 중'}</strong>
              {startAt && <span>{shortWhen(startAt)}{perf?.facilityName ? ` · ${perf.facilityName}` : ''}</span>}
              {entryLeft > 0 && <span className="hint">입장 시간 {formatCountdown(entryLeft)} 남음</span>}
            </div>
          </section>
          <section className="card">
            <h2>좌석 {hold.seatIds.length}석</h2>
            <ul className="seat-rows">
              {(seats ?? []).map((s) => (
                <li key={s.seatId}>
                  <span>{seatLabel(s)} · {s.grade}</span>
                  <span>{won(s.price)}</span>
                </li>
              ))}
            </ul>
          </section>
          <section className="card">
            <h2>결제 수단</h2>
            <fieldset className="plain">
              <legend className="sr-only">테스트 카드</legend>
              {TEST_CARDS.map((c) => (
                <label key={c.token} className="radio">
                  <input type="radio" name="card" checked={token === c.token} onChange={() => setToken(c.token)} />
                  테스트 카드 · {c.label} <span className="hint">{c.hint}</span>
                </label>
              ))}
            </fieldset>
            <p className="hint">시연용 가짜 결제입니다. 실제 결제는 일어나지 않고 카드 번호도 받지 않아요.</p>
          </section>
          {startAt && <p className="hint refund-note">{deadlineLabel(startAt)}까지 취소하면 전액 환불돼요. 그 뒤에는 취소할 수 없어요.</p>}
        </div>
        <aside className="pay-aside" aria-label="결제 금액">
          <h2>결제 금액</h2>
          <div className="pay-rows">
            <div><span>좌석 {hold.seatIds.length}석</span><span>{order ? won(order.amount) : '-'}</span></div>
          </div>
          <div className="pay-total">
            <span>합계</span>
            <strong>{order ? won(order.amount) : '-'}</strong>
          </div>
          <Button variant="primary" disabled={!payable} onClick={() => void pay()}>결제하기</Button>
          {!order && !error && <p className="hint" role="status">주문을 만드는 중</p>}
          {startAt && <p className="hint pay-note">{deadlineLabel(startAt)}까지 취소하면 전액 환불돼요. 좌석 점유 시간이 끝나면 좌석이 풀려요.</p>}
        </aside>
      </div>
    </div>
  )
}
