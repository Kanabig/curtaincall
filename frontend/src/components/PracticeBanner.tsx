import { Link, useMatch } from 'react-router-dom'
import { useAuth } from '../auth'
import { PRACTICE_NOTICE, practiceStore } from '../practice'

/** 연습 회차의 대기열·좌석·결제 화면 위에 붙는 표시 */
export function PracticeBanner() {
  const { user } = useAuth()
  const m = useMatch('/sessions/:sessionId/*')
  const rec = m?.params.sessionId ? practiceStore.forSession(user?.id, m.params.sessionId) : null
  if (!rec) return null
  return (
    <div className="practice-banner" role="note">
      <strong>연습 중</strong>
      <span>{PRACTICE_NOTICE}</span>
      <Link to={`/practice/${rec.practiceId}`}>결과 보기</Link>
    </div>
  )
}
