import { Link, Route, Routes } from 'react-router-dom'
import { ResultPanel } from '../components/ResultPanel'
import CheckoutPage from './CheckoutPage'
import EntryPage from './EntryPage'
import LobbyPage from './LobbyPage'
import OrderPage from './OrderPage'
import QueuePage from './QueuePage'
import { RoundPage } from './Placeholders'
import ResultPage from './ResultPage'
import SeatPage from './SeatPage'

export default function PracticeApp() {
  return (
    <>
      <header className="practice-top">
        <Link to="/" className="brand">curtain<span>call</span></Link>
        <span>티켓팅 연습</span>
      </header>
      <main>
        <Routes>
          <Route index element={<EntryPage />} />
          <Route path="lobby" element={<LobbyPage />} />
          <Route path="queue/:sessionId" element={<QueuePage />} />
          <Route path="round" element={<RoundPage />} />
          <Route path="sessions/:sessionId/seats" element={<SeatPage />} />
          <Route path="sessions/:sessionId/checkout" element={<CheckoutPage />} />
          <Route path="orders/:orderId" element={<OrderPage />} />
          <Route path="result" element={<ResultPage />} />
          <Route path="*" element={<ResultPanel tone="gray" mark="?" title="페이지를 찾을 수 없어요" desc="주소가 바뀌었거나 없는 페이지예요." primary={{ label: '처음으로', to: '/' }} />} />
        </Routes>
      </main>
      <footer>공연 정보 출처: (재)예술경영지원센터 공연예술통합전산망(www.kopis.or.kr)</footer>
    </>
  )
}
