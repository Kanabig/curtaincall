import { useEffect, useState } from 'react'
import { Link, useNavigate } from 'react-router-dom'
import { api } from '../api'
import type { Reservation } from '../api/types'
import { useAuth } from '../auth'
import { LoginRequired } from '../components/ResultPanel'
import { useSeats, useShow } from '../showInfo'
import { deadlineLabel, isUpcoming, seatSummary, shortWhen } from '../ticket'

export default function MyPage() {
  const { user, loading, logout } = useAuth()
  const navigate = useNavigate()
  const [leaving, setLeaving] = useState(false)
  const [next, setNext] = useState<{ item: Reservation; count: number } | null>(null)

  useEffect(() => {
    if (loading || !user) return
    let stale = false
    // 가까운 공연 하나와 건수만 필요하다. 못 읽어도 MY 화면은 열린다
    api
      .reservations(0, undefined, 50)
      .then((d) => {
        const now = Date.now()
        const up = d.items.filter((r) => isUpcoming(r, now)).sort((a, b) => Date.parse(a.sessionStartAt) - Date.parse(b.sessionStartAt))
        if (!stale) setNext(up[0] ? { item: up[0], count: up.length } : null)
      })
      .catch(() => undefined)
    return () => {
      stale = true
    }
  }, [loading, user])

  // 로그아웃으로 user가 비는 순간 '로그인이 필요해요'가 깜박이지 않게 이동할 때까지 비워 둔다
  if (loading || leaving) return <p role="status">{leaving ? '로그아웃하는 중' : '불러오는 중'}</p>
  if (!user) return <LoginRequired />

  return (
    <div className="my">
      <h1 className="sr-only">MY</h1>
      <nav aria-label="MY 메뉴" className="my-menu">
        <Link to="/my" aria-current="page">내 정보</Link>
        <Link to="/reservations">예매 내역</Link>
        <button type="button" onClick={() => {
            setLeaving(true)
            void logout().finally(() => navigate('/login'))
          }}>로그아웃</button>
      </nav>
      <div className="my-main">
        <section className="card my-profile">
          <div className="avatar" aria-hidden="true">{user.name.slice(0, 1)}</div>
          <div>
            <strong>{user.name}</strong>
            <span className="hint">{user.email}</span>
          </div>
        </section>
        <section className="card">
          <div className="my-head">
            <h2>다가오는 공연{next ? ` ${next.count}건` : ''}</h2>
            <Link to="/reservations">예매 내역 전체</Link>
          </div>
          {next ? <Upcoming r={next.item} /> : <p className="hint">다가오는 공연이 없어요.</p>}
        </section>
        <section className="card" aria-label="취소·환불 안내">
          <h2>취소·환불 안내</h2>
          <p className="hint">공연 전날 23:59까지 취소하면 결제 금액이 전액 환불돼요. 그 뒤에는 취소할 수 없어요. 취소는 예매 상세에서 할 수 있어요.</p>
        </section>
      </div>
    </div>
  )
}

function Upcoming({ r }: { r: Reservation }) {
  const show = useShow(r.sessionId)
  const seats = useSeats(r.sessionId, r.seatIds)
  return (
    <Link to={`/reservations/${r.reservationId}`} className="my-upcoming">
      <strong>{show?.performance.name ?? `회차 ${r.sessionId}`}</strong>
      <span className="hint">
        {shortWhen(r.sessionStartAt)}{seats?.length ? ` · ${seatSummary(seats)}` : ''} · {deadlineLabel(r.sessionStartAt)}까지 취소 가능
      </span>
    </Link>
  )
}
