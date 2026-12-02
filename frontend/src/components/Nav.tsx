import { Link, NavLink, useLocation } from 'react-router-dom'
import { useAuth } from '../auth'

// 1280px 이상은 위 메뉴, 그보다 좁으면 주 메뉴를 하단 메뉴로 옮기고 위에는 계정 동작만 남긴다
export function TopNav() {
  const { user } = useAuth()
  const loc = useLocation()
  return (
    <header className="top">
      <div className="top-inner">
        <Link to="/" className="brand">curtain<span>call</span></Link>
        <nav aria-label="주 메뉴">
          <NavLink to="/" end className="pc-only">홈</NavLink>
          <NavLink to="/performances" className="pc-only">공연 목록</NavLink>
          {user && <NavLink to="/reservations" className="pc-only">예매내역</NavLink>}
          {user?.role === 'ADMIN' && <NavLink to="/admin">관리</NavLink>}
          {user ? (
            <NavLink to="/my" className="nav-account pc-only">MY</NavLink>
          ) : (
            <NavLink to="/login" state={{ from: `${loc.pathname}${loc.search}` }} className="nav-account">로그인</NavLink>
          )}
        </nav>
      </div>
    </header>
  )
}

// 결제·예매 상세처럼 아래에 고정 버튼이 있는 화면에서는 하단 메뉴를 숨긴다
const FOCUS_PAGE = /^\/(sessions\/[^/]+\/checkout|orders\/|reservations\/[^/]+)/

export function BottomNav() {
  const { pathname } = useLocation()
  if (FOCUS_PAGE.test(pathname)) return null
  return (
    <nav aria-label="하단 메뉴" className="bottom-nav">
      <NavLink to="/" end>홈</NavLink>
      <NavLink to="/reservations">예매내역</NavLink>
      <NavLink to="/my">MY</NavLink>
    </nav>
  )
}
