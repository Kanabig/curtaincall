import { Link, Route, Routes } from 'react-router-dom'
import EntryPage from './EntryPage'
import LobbyPage from './LobbyPage'
import QueuePage from './QueuePage'
import { ResultPage, RoundPage } from './Placeholders'
import SeatPage from './SeatPage'

export default function PracticeApp() {
  return (
    <>
      <header className="practice-top">
        <Link to="/practice" className="brand">curtain<span>call</span></Link>
        <span>티켓팅 연습</span>
      </header>
      <main>
        <Routes>
          <Route index element={<EntryPage />} />
          <Route path="lobby" element={<LobbyPage />} />
          <Route path="queue/:sessionId" element={<QueuePage />} />
          <Route path="round" element={<RoundPage />} />
          <Route path="sessions/:sessionId/seats" element={<SeatPage />} />
          <Route path="result" element={<ResultPage />} />
        </Routes>
      </main>
    </>
  )
}
