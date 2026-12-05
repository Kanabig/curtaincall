import { useEffect, useState } from 'react'
import { Link } from 'react-router-dom'
import { api } from '../api'
import type { Reservation } from '../api/types'
import { useAuth } from '../auth'
import { ErrorPanel, LoginRequired } from '../components/ResultPanel'
import { Badge, EmptyState, type Tone } from '../components/ui'
import { won } from '../format'
import { practiceStore } from '../practice'
import { useSeats, useShow } from '../showInfo'
import { VIEW_TEXT, deadlineLabel, isUpcoming, reservationView, seatSummary, shortWhen, type ReservationView } from '../ticket'

const PAGE_SIZE = 50
const MAX_PAGES = 10

const TONE: Record<ReservationView, Tone> = { ACTIVE: 'success', CANCELING: 'warn', CANCELLED: 'neutral', WATCHED: 'neutral' }

type Tab = 'UPCOMING' | 'PAST'

/** 예매 내역은 확정된 예매만 있다. 탭 개수를 알려면 전부 필요하므로 페이지를 이어서 읽는다 */
async function loadAll(): Promise<Reservation[]> {
  const all: Reservation[] = []
  for (let page = 0; page < MAX_PAGES; page++) {
    const d = await api.reservations(page, undefined, PAGE_SIZE)
    all.push(...d.items)
    if (page + 1 >= d.totalPages) break
  }
  return all
}

export default function ReservationListPage() {
  const { user, loading } = useAuth()
  const [items, setItems] = useState<Reservation[] | null>(null)
  const [error, setError] = useState<unknown>(null)
  const [tab, setTab] = useState<Tab>('UPCOMING')
  const [now] = useState(() => Date.now())

  const [attempt, setAttempt] = useState(0)

  useEffect(() => {
    if (loading || !user) return
    let stale = false
    loadAll()
      .then((d) => !stale && setItems(d))
      .catch((e) => !stale && setError(e))
    return () => {
      stale = true
    }
  }, [loading, user, attempt])

  const load = () => {
    setError(null)
    setAttempt(attempt + 1)
  }

  if (!loading && !user) return <LoginRequired />
  if (error) return <ErrorPanel error={error} onRetry={load} />

  const upcoming = (items ?? []).filter((r) => isUpcoming(r, now)).sort((a, b) => Date.parse(a.sessionStartAt) - Date.parse(b.sessionStartAt))
  const past = (items ?? []).filter((r) => !isUpcoming(r, now)).sort((a, b) => Date.parse(b.sessionStartAt) - Date.parse(a.sessionStartAt))
  const shown = tab === 'UPCOMING' ? upcoming : past

  return (
    <section className="reservations">
      <h1>예매 내역</h1>
      {!items && <p role="status">불러오는 중</p>}
      {items && items.length === 0 && (
        <EmptyState title="아직 예매한 공연이 없어요">
          <p>보고 싶은 공연을 찾아 예매해 보세요.<br />예매하면 여기서 좌석과 취소 기한을 볼 수 있어요.</p>
          <Link to="/performances" className="btn btn-primary">공연 둘러보기</Link>
        </EmptyState>
      )}
      {items && items.length > 0 && (
        <>
          <div role="tablist" aria-label="예매 상태" className="tabs">
            <button role="tab" aria-selected={tab === 'UPCOMING'} onClick={() => setTab('UPCOMING')}>다가오는 공연 <span>{upcoming.length}</span></button>
            <button role="tab" aria-selected={tab === 'PAST'} onClick={() => setTab('PAST')}>지난·취소 <span>{past.length}</span></button>
          </div>
          {shown.length === 0 ? (
            <EmptyState title={tab === 'UPCOMING' ? '다가오는 공연이 없어요' : '지난·취소한 예매가 없어요'} />
          ) : (
            <table className="res-table">
              <thead>
                <tr><th>공연</th><th>일시</th><th>좌석</th><th>결제</th><th>상태</th><th>{tab === 'UPCOMING' ? '취소 가능' : '비고'}</th></tr>
              </thead>
              <tbody>
                {shown.map((r) => <Row key={r.reservationId} r={r} now={now} />)}
              </tbody>
            </table>
          )}
        </>
      )}
    </section>
  )
}

function Row({ r, now }: { r: Reservation; now: number }) {
  const show = useShow(r.sessionId)
  const seats = useSeats(r.sessionId, r.seatIds)
  const view = reservationView(r, now)
  const name = show?.performance.name ?? `회차 ${r.sessionId}`
  const note =
    view === 'ACTIVE' ? `${deadlineLabel(r.sessionStartAt)}까지` : view === 'CANCELLED' ? '환불 완료' : view === 'CANCELING' ? '환불 처리 중' : '-'
  return (
    <tr>
      <td data-label="공연"><Link to={`/reservations/${r.reservationId}`}><strong>{name}</strong></Link>{practiceStore.isPracticeSession(r.sessionId) && <> <Badge>연습</Badge></>}</td>
      <td data-label="일시">{shortWhen(r.sessionStartAt)}</td>
      <td data-label="좌석">{seats?.length ? seatSummary(seats) : `${r.seatIds.length}석`}</td>
      <td data-label="결제">{won(r.amount)}{view === 'CANCELLED' ? ' 환불' : ''}</td>
      <td data-label="상태"><Badge tone={TONE[view]}>{VIEW_TEXT[view]}</Badge></td>
      <td data-label="비고">{note}</td>
    </tr>
  )
}
