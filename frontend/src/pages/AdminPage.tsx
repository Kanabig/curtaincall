import { Navigate, NavLink, Route, Routes, useLocation } from 'react-router-dom'
import { useAuth } from '../auth'
import RegisterTab from './admin/RegisterTab'
import SessionsTab from './admin/SessionsTab'

export default function AdminPage() {
  const { user, loading } = useAuth()
  const loc = useLocation()
  if (loading) return <p>불러오는 중</p>
  if (!user) return <Navigate to="/login" state={{ from: `${loc.pathname}${loc.search}` }} replace />
  if (user.role !== 'ADMIN') return <Navigate to="/" replace />
  return (
    <div className="admin">
      <h1>관리</h1>
      <nav aria-label="관리 메뉴" className="admin-tabs">
        <NavLink to="/admin" end>공연 등록</NavLink>
        <NavLink to="/admin/sessions">회차 관리</NavLink>
      </nav>
      <Routes>
        <Route index element={<RegisterTab />} />
        <Route path="sessions" element={<SessionsTab />} />
      </Routes>
    </div>
  )
}
