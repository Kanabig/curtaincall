import { useCallback, useEffect, useState } from 'react'
import { Link, useParams } from 'react-router-dom'
import { api } from '../api'
import { ApiError, errorMessage } from '../api/client'
import type { ReservationDetail } from '../api/types'
import { useAuth } from '../auth'
import { Modal } from '../components/Modal'
import { ErrorPanel, LoginRequired } from '../components/ResultPanel'
import { Badge, Button } from '../components/ui'
import { won } from '../format'
import { cancelDeadline, idempotency, shouldPollReservation } from '../orderFlow'
import { useSeats, useShow } from '../showInfo'
import { VIEW_TEXT, deadlineLabel, fullWhen, reservationView, seatSummary, shortWhen } from '../ticket'

const POLL_MS = 2000

export default function ReservationPage() {
  const { id = '' } = useParams()
  const { user, loading } = useAuth()
  const [r, setR] = useState<ReservationDetail | null>(null)
  const [loadError, setLoadError] = useState<unknown>(null)
  const [error, setError] = useState<string | null>(null)
  const [raced, setRaced] = useState(false)
  const [confirming, setConfirming] = useState(false)
  const [busy, setBusy] = useState(false)
  const [now, setNow] = useState(() => Date.now())
  const show = useShow(r?.sessionId)
  const seats = useSeats(r?.sessionId, r?.seats.map((s) => s.seatId) ?? [])

  const load = useCallback(() => api.reservation(id), [id])
  const [attempt, setAttempt] = useState(0)

  useEffect(() => {
    if (loading || !user) return
    let stale = false
    load()
      .then((d) => !stale && setR(d))
      .catch((e) => !stale && setLoadError(e))
    return () => {
      stale = true
    }
  }, [loading, user, load, attempt])

  const reload = () => {
    setLoadError(null)
    setAttempt(attempt + 1)
  }

  // 기한이 지나는 순간 버튼이 꺼지도록 시각을 갱신한다
  useEffect(() => {
    const t = setInterval(() => setNow(Date.now()), 1000)
    return () => clearInterval(t)
  }, [])

  // 취소 요청 뒤(CANCEL_REQUESTED)에는 환불이 끝날 때까지 상태를 폴링한다
  const polling = r ? shouldPollReservation(r.status) : false
  useEffect(() => {
    if (!polling) return
    const t = setInterval(() => {
      load()
        .then((d) => {
          setR(d)
          setError(null)
        })
        .catch((e) => setError(errorMessage(e)))
    }, POLL_MS)
    return () => clearInterval(t)
  }, [polling, load])

  const cancel = async () => {
    if (!r) return
    setBusy(true)
    setError(null)
    try {
      const res = await api.cancelReservation(r.reservationId, idempotency.keyFor(`cancel:${r.reservationId}`))
      setR({ ...r, status: res.status })
      setConfirming(false)
    } catch (e) {
      setConfirming(false)
      // 누르는 사이 기한이 지났다. 예매는 그대로 유지된다
      if (e instanceof ApiError && e.code === 'CANCEL_DEADLINE_PASSED') setRaced(true)
      else setError(errorMessage(e))
    } finally {
      setBusy(false)
    }
  }

  if (!loading && !user) return <LoginRequired />
  if (loadError) return <ErrorPanel error={loadError} onRetry={reload} />
  if (!r) return <p role="status">불러오는 중</p>

  const view = reservationView(r, now)
  const deadline = cancelDeadline(r.sessionStartAt)
  const pastDeadline = deadline.getTime() < now || raced
  const name = show?.performance.name ?? `회차 ${r.sessionId}`
  const seatText = seats?.length ? seatSummary(seats) : `${r.seats.length}석`
  const grades = [...new Set(r.seats.map((s) => `${s.grade} ${won(s.price)}`))]
  const gradeText = grades.length === 1 ? `${grades[0]} × ${r.seats.length}` : grades.join(', ')
  const badgeTone = view === 'ACTIVE' ? 'success' : view === 'CANCELING' ? 'warn' : 'neutral'
  const dl = deadlineLabel(r.sessionStartAt)

  let note: string
  let noteTone: 'info' | 'wait' | 'danger' | 'plain' = 'plain'
  if (view === 'CANCELING') {
    note = '환불을 처리하고 있어요. 잠시만 기다려 주세요. 환불이 끝나면 좌석이 다시 판매돼요.'
  } else if (view === 'CANCELLED') {
    note = `취소되었고 결제 금액 ${won(r.amount)}이 환불되었어요.`
  } else if (view === 'WATCHED') {
    note = '관람이 끝난 예매예요.'
  } else if (raced) {
    note = `취소를 누른 사이 취소 기한(${dl})이 지나 취소하지 못했어요. 예매는 그대로 유지돼요.`
    noteTone = 'danger'
  } else if (pastDeadline) {
    note = '공연 전날 23:59가 지나 취소할 수 없어요.'
  } else {
    note = `${dl}까지 취소하면 ${won(r.amount)}이 전액 환불돼요.`
    noteTone = 'info'
  }
  const cancellable = view === 'ACTIVE' && !pastDeadline
  const showCancel = view === 'ACTIVE'

  return (
    <div className="reservation">
      <div className="page-head">
        <Link to="/reservations">← 예매 내역</Link>
        <h1 className="sr-only">예매 상세</h1>
      </div>
      {error && <p role="alert" className="error">{error}</p>}
      <div className="reservation-body">
        <section className="card res-main">
          {show?.performance.poster ? <img className="res-poster" src={show.performance.poster} alt="" /> : <div className="poster-fallback" aria-hidden="true" />}
          <div>
            <Badge tone={badgeTone}>{VIEW_TEXT[view]}</Badge>
            <h2 className="res-name">{name}</h2>
            <dl>
              <dt>일시</dt><dd>{fullWhen(r.sessionStartAt)}</dd>
              {show?.performance.facilityName && (<><dt>장소</dt><dd>{show.performance.facilityName}</dd></>)}
              <dt>좌석</dt><dd>{seatText}<br /><span className="hint">{gradeText}</span></dd>
              <dt>예매 번호</dt><dd>{r.reservationId}</dd>
              <dt>결제</dt><dd>테스트 카드 · {won(r.amount)}</dd>
            </dl>
            {(view === 'ACTIVE' || view === 'CANCELING') && (
              <div className="entry-guide" role="note" aria-label="입장 안내">
                <strong>입장 안내</strong>
                <span>종이 티켓은 따로 없어요. 공연장 입구에서 예매 번호와 좌석이 보이는 이 화면을 보여 주세요. 휠체어석은 입장 전 공연장 안내를 따라 주세요.</span>
              </div>
            )}
          </div>
        </section>
        <aside className="cancel-bar" aria-label="취소와 환불">
          <h2>취소와 환불</h2>
          <div className={`res-note res-note-${noteTone}`} role={noteTone === 'danger' || view === 'CANCELING' ? 'status' : undefined}>{note}</div>
          {showCancel && (
            cancellable ? (
              <Button variant="danger" disabled={busy} onClick={() => setConfirming(true)}>예매 취소</Button>
            ) : (
              <Button disabled>취소 기한이 지났어요</Button>
            )
          )}
          <p className="hint cancel-help">취소하면 환불을 먼저 처리하고, 환불이 끝나면 좌석이 다시 판매돼요. 기한이 지나면 버튼이 꺼져요.</p>
        </aside>
      </div>
      {confirming && (
        <Modal title="예매를 취소할까요?" role="alertdialog" onClose={() => !busy && setConfirming(false)}>
          <p>{name} · {shortWhen(r.sessionStartAt)}<br />{seatText}</p>
          <p className="hint">결제 금액 {won(r.amount)}이 전액 환불돼요. 취소한 좌석은 다른 분께 다시 판매되고, 되돌릴 수 없어요.</p>
          <div className="actions">
            <Button disabled={busy} onClick={() => setConfirming(false)}>돌아가기</Button>
            <Button variant="danger" disabled={busy} onClick={() => void cancel()}>예매 취소</Button>
          </div>
        </Modal>
      )}
    </div>
  )
}
