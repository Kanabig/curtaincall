import { NavLink, Route, Routes } from 'react-router-dom'
import { useAuth } from '../auth'
import RegisterTab from './admin/RegisterTab'
import SessionsTab from './admin/SessionsTab'

export default function AdminPage() {
  const { user, loading } = useAuth()
  if (loading) return <p>불러오는 중</p>
  if (user?.role !== 'ADMIN') return <p role="alert" className="error">관리자만 접근할 수 있습니다.</p>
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
