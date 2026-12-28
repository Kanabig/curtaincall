import { useEffect, useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { api } from '../api'
import { ApiError, errorMessage } from '../api/client'
import type { OrderDetail } from '../api/types'
import { useAuth } from '../auth'
import { ResultPanel } from '../components/ResultPanel'
import { Button } from '../components/ui'
import { entryTokens } from '../entryToken'
import { won } from '../format'
import { holdStore } from '../holdStore'
import { sendAgain, startPaymentChecked } from '../postPolicy'
import { TEST_CARDS, checkoutStore, idempotency } from '../orderFlow'
import { isTransient, withRetry } from '../readPolicy'
import { formatCountdown, remainingSeconds } from '../seatGrid'
import { useSeats } from '../showInfo'
import { seatLabel } from '../ticket'
import { isUrgent } from './holdTimer'
import { currentRules, roundTitle } from './lobby'
import { checkoutRestore, rememberHold } from './myHolds'
import { EXPIRED_PANEL_DESC, LATE_PANEL, LATE_PAY_NOTICE, PRACTICE_NOTE, PRACTICE_PATHS } from './orderMessages'
import { queuePath } from './paths'

const EXPIRY_RETRY_MS = 3000
const HOLDS_RETRY_MS = [1000]

export default function PracticeCheckoutPage() {
  const { sessionId = '' } = useParams()
  const { user, loading } = useAuth()
  const navigate = useNavigate()
  const [hold, setHold] = useState(() => holdStore.get(sessionId))
  // 이 탭에 점유가 없으면 서버에 물어본 뒤에 판단한다
  const [restoring, setRestoring] = useState(() => hold === null)
  const [restoreError, setRestoreError] = useState<string | null>(null)
  const [restoreAttempt, setRestoreAttempt] = useState(0)
  const [order, setOrder] = useState<OrderDetail | null>(null)
  const [token, setToken] = useState<string>(TEST_CARDS[0].token)
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const [expired, setExpired] = useState(false)
  const [now, setNow] = useState(() => Date.now())
  const [loadAttempt, setLoadAttempt] = useState(0)
  const [expiryAttempt, setExpiryAttempt] = useState(0)
  const seats = useSeats(sessionId, hold?.seatIds ?? [])

  useEffect(() => {
    const t = setInterval(() => setNow(Date.now()), 1000)
    return () => clearInterval(t)
  }, [])

  const left = hold ? remainingSeconds(Date.parse(hold.expiresAt), now) : 0
  // 최소 잔여 시간은 라운드 규칙값을 따르고, 서버가 HOLD_EXPIRING으로 막아도 늦은 것으로 본다
  const [late, setLate] = useState(false)
  const tooLate = left < currentRules().minHoldRemainingSeconds || late

  useEffect(() => {
    if (loading || !user || !restoring) return
    let stale = false
    ;(async () => {
      const { holds } = await withRetry(() => api.myHolds(sessionId), HOLDS_RETRY_MS)
      if (stale) return
      const found = checkoutRestore(holds)
      if (found.kind === 'order') return navigate(PRACTICE_PATHS.order(found.orderId), { replace: true })
      if (found.kind === 'hold') {
        rememberHold(sessionId, found.hold)
        // 새 탭에는 입장 토큰이 없다. 입장 상태면 다시 받고, 아니면 대기열을 거친다
        if (!entryTokens.get(sessionId)) {
          const entry = await api.queueStatus(sessionId).catch(() => null)
          if (stale) return
          if (entry?.status !== 'ADMITTED') return navigate(queuePath(sessionId), { replace: true })
          entryTokens.set(sessionId, entry.entryToken, entry.expiresAt)
        }
        setHold(found.hold)
      }
      setRestoring(false)
    })().catch((e) => {
      if (!stale) setRestoreError(errorMessage(e))
    })
    return () => {
      stale = true
    }
  }, [loading, user, restoring, sessionId, navigate, restoreAttempt])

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
        try {
          orderId = (await sendAgain(() => api.createOrder(hold.holdId, entry.token, idempotency.keyFor(`order:${hold.holdId}`)))).orderId
        } catch (e) {
          // 다른 탭에서 이미 만든 주문이면 그 주문을 이어 간다
          if (!(e instanceof ApiError && e.code === 'ORDER_ALREADY_EXISTS')) throw e
          const made = (await api.myHolds(sessionId)).holds.find((h) => h.holdId === hold.holdId)?.orderId
          if (!made) throw e
          orderId = made
        }
        checkoutStore.set(hold.holdId, orderId)
      }
      const detail = await api.order(orderId)
      if (stale) return
      if (detail.status !== 'PENDING_PAYMENT') navigate(PRACTICE_PATHS.order(orderId), { replace: true })
      else setOrder(detail)
    })().catch((e) => {
      if (stale) return
      if (e instanceof ApiError && e.code === 'HOLD_EXPIRING') setLate(true)
      else setError(errorMessage(e))
    })
    return () => {
      stale = true
    }
  }, [loading, user, hold, sessionId, navigate, tooLate, loadAttempt])

  // 주문을 만든 뒤 점유가 끝나면 주문을 다시 확인한다. 결제 전이면 만료 화면, 아니면 진행 화면으로 보낸다
  const orderId = order?.orderId
  useEffect(() => {
    if (!orderId || left > 0 || busy) return
    let stale = false
    let retry: ReturnType<typeof setTimeout> | undefined
    api
      .order(orderId)
      .then((d) => {
        if (stale) return
        // 결제 전이면 만료 화면, 이미 진행 중이면 주문 상태 화면
        if (d.status === 'PENDING_PAYMENT') setExpired(true)
        else navigate(PRACTICE_PATHS.order(orderId), { replace: true })
      })
      .catch((e) => {
        if (stale) return
        setError(errorMessage(e))
        // left는 0에 머물러 effect가 다시 돌지 않으니 직접 다시 확인한다
        if (isTransient(e)) retry = setTimeout(() => setExpiryAttempt((n) => n + 1), EXPIRY_RETRY_MS)
      })
    return () => {
      stale = true
      clearTimeout(retry)
    }
  }, [orderId, left, busy, navigate, expiryAttempt])

  const pay = async () => {
    if (!order) return
    const entry = entryTokens.get(sessionId)
    if (!entry) return setError(errorMessage(new ApiError(403, { code: 'ENTRY_TOKEN_INVALID' })))
    setBusy(true)
    setError(null)
    try {
      await startPaymentChecked(
        () => api.startPayment(order.orderId, token, entry.token, idempotency.keyFor(`pay:${order.orderId}`)),
        async () => (await api.order(order.orderId)).status,
      )
      navigate(PRACTICE_PATHS.order(order.orderId))
    } catch (e) {
      // 이미 시작된 결제(ORDER_NOT_PAYABLE)는 진행 화면에서 상태를 이어서 본다
      if (e instanceof ApiError && e.code === 'ORDER_NOT_PAYABLE') navigate(PRACTICE_PATHS.order(order.orderId))
      else if (e instanceof ApiError && e.code === 'HOLD_EXPIRING') setLate(true)
      else setError(errorMessage(e))
    } finally {
      setBusy(false)
    }
  }

  if (!loading && !user) return <ResultPanel mark="→" title="참가가 필요해요" desc="닉네임을 정하고 연습에 참가해 주세요." primary={{ label: '참가 화면으로', to: PRACTICE_PATHS.entry }} />
  const again = { label: '좌석 다시 고르기', to: PRACTICE_PATHS.seats(sessionId) }
  const toShow = { label: '라운드로', to: PRACTICE_PATHS.round }
  if (restoreError) {
    return (
      <ResultPanel
        role="alert"
        tone="red"
        mark="!"
        title="점유를 확인하지 못했어요"
        desc={restoreError}
        primary={{ label: '다시 시도', onClick: () => { setRestoreError(null); setRestoreAttempt(restoreAttempt + 1) } }}
        secondary={toShow}
      />
    )
  }
  if (restoring) return <p role="status">점유를 확인하는 중</p>
  if (!hold || expired) {
    return (
      <ResultPanel
        role="alert"
        tone="red"
        mark="!"
        title="좌석 점유 시간이 지났어요"
        desc={EXPIRED_PANEL_DESC}
        primary={again}
        secondary={toShow}
      />
    )
  }
  if (late || (tooLate && !order)) {
    return (
      <ResultPanel
        role="alert"
        tone="red"
        mark="!"
        title={late || left > 0 ? LATE_PANEL.title : '좌석 점유 시간이 지났어요'}
        desc={late || left > 0 ? LATE_PANEL.desc : EXPIRED_PANEL_DESC}
        primary={again}
        secondary={toShow}
      />
    )
  }

  const entryLeft = remainingSeconds(entryTokens.get(sessionId)?.expiresAt ?? 0, now)
  const payable = !!order && !busy && !tooLate

  return (
    <div className="checkout">
      <div className="page-head">
        <Link to={PRACTICE_PATHS.seats(sessionId)}>← 좌석 선택</Link>
        <h1>주문 확인</h1>
        <span className={`pill ${isUrgent(left, currentRules().holdSeconds) ? 'pill-danger' : ''}`} role="timer" aria-label="좌석 점유 남은 시간">좌석 점유 {formatCountdown(left)}</span>
      </div>
      {error && <p role="alert" className="error">{error}</p>}
      {error && !order && <Button onClick={() => { setError(null); setLoadAttempt(loadAttempt + 1) }}>다시 시도</Button>}
      <div className="checkout-body">
        <div className="checkout-main">
          <section className="card show-card">
            <div>
              <strong>{roundTitle(sessionId)}</strong>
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
            <p className="hint">연습용 가짜 결제입니다. 카드 번호도 받지 않아요.</p>
          </section>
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
          {!tooLate && isUrgent(left, currentRules().holdSeconds) && <p className="banner banner-warn" role="status">{LATE_PAY_NOTICE}</p>}
          <Button variant="primary" disabled={!payable} onClick={() => void pay()}>결제하기</Button>
          {!order && !error && <p className="hint" role="status">주문을 만드는 중</p>}
          <p className="hint pay-note">{PRACTICE_NOTE} 좌석 점유 시간이 끝나면 좌석이 풀려요.</p>
        </aside>
      </div>
    </div>
  )
}
