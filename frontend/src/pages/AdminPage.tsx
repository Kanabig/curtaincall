import { Navigate, NavLink, Route, Routes, useLocation } from 'react-router-dom'
import { useAuth } from '../auth'
import { adminRedirect } from '../pageRules'
import DemoTab from './admin/DemoTab'
import RegisterTab from './admin/RegisterTab'
import SessionsTab from './admin/SessionsTab'

export default function AdminPage() {
  const { user, loading } = useAuth()
  const loc = useLocation()
  if (loading) return <p>불러오는 중</p>
  const away = adminRedirect(user, loc)
  if (away) return <Navigate to={away.to} state={away.state} replace />
  return (
    <div className="admin">
      <h1>관리</h1>
      <nav aria-label="관리 메뉴" className="admin-tabs">
        <NavLink to="/admin" end>공연 등록</NavLink>
        <NavLink to="/admin/sessions">회차 관리</NavLink>
        <NavLink to="/admin/demo">시연</NavLink>
      </nav>
      <Routes>
        <Route index element={<RegisterTab />} />
        <Route path="sessions" element={<SessionsTab />} />
        <Route path="demo" element={<DemoTab />} />
      </Routes>
    </div>
  )
}
