import { Route, Routes } from 'react-router-dom'
import { BottomNav, TopNav } from './components/Nav'
import { PracticeBanner } from './components/PracticeBanner'
import AdminPage from './pages/AdminPage'
import CheckoutPage from './pages/CheckoutPage'
import HomePage from './pages/HomePage'
import AuthPage from './pages/AuthPage'
import MyPage from './pages/MyPage'
import { ResultPanel } from './components/ResultPanel'
import PerformanceDetailPage from './pages/PerformanceDetailPage'
import OrderPage from './pages/OrderPage'
import PracticeResultPage from './pages/PracticeResultPage'
import PracticeStartPage from './pages/PracticeStartPage'
import PerformanceListPage from './pages/PerformanceListPage'
import QueuePage from './pages/QueuePage'
import ReservationListPage from './pages/ReservationListPage'
import ReservationPage from './pages/ReservationPage'
import SeatPage from './pages/SeatPage'

export default function App() {
  return (
    <>
      <TopNav />
      <PracticeBanner />
      <main>
        <Routes>
          <Route path="/" element={<HomePage />} />
          <Route path="/performances" element={<PerformanceListPage />} />
          <Route path="/performances/:id" element={<PerformanceDetailPage />} />
          <Route path="/performances/:id/practice" element={<PracticeStartPage />} />
          <Route path="/practice/:practiceId" element={<PracticeResultPage />} />
          <Route path="/admin/*" element={<AdminPage />} />
          <Route path="/sessions/:sessionId/queue" element={<QueuePage />} />
          <Route path="/sessions/:sessionId/seats" element={<SeatPage />} />
          <Route path="/sessions/:sessionId/checkout" element={<CheckoutPage />} />
          <Route path="/orders/:orderId" element={<OrderPage />} />
          <Route path="/reservations" element={<ReservationListPage />} />
          <Route path="/reservations/:id" element={<ReservationPage />} />
          <Route path="/my" element={<MyPage />} />
          <Route path="/login" element={<AuthPage initial="login" />} />
          <Route path="/signup" element={<AuthPage initial="signup" />} />
          <Route path="*" element={<ResultPanel tone="gray" mark="?" title="페이지를 찾을 수 없어요" desc="주소가 바뀌었거나 없는 페이지예요." primary={{ label: '홈으로', to: '/' }} />} />
        </Routes>
      </main>
      <footer>공연 정보 출처: (재)예술경영지원센터 공연예술통합전산망(www.kopis.or.kr)</footer>
      <BottomNav />
    </>
  )
}
