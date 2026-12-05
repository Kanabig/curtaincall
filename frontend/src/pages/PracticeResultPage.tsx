import { useEffect, useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { api } from '../api'
import { ApiError } from '../api/client'
import type { PracticeResult, Reservation } from '../api/types'
import { useAuth } from '../auth'
import { ErrorPanel, LoginRequired, ResultPanel } from '../components/ResultPanel'
import { Badge } from '../components/ui'
import { PRACTICE_NOTICE, isRunning, practiceStore, resultRows } from '../practice'

const POLL_MS = 2000
const STATUS_TEXT = { COUNTDOWN: '오픈 대기', RUNNING: '진행 중', FINISHED: '종료', EXPIRED: '보존 시간 경과' } as const

export default function PracticeResultPage() {
  const { practiceId = '' } = useParams()
  const { user, loading } = useAuth()
  const navigate = useNavigate()
  const [result, setResult] = useState<PracticeResult | null>(null)
  const [error, setError] = useState<unknown>(null)
  const [mine, setMine] = useState<Reservation[] | null>(null)
  const [attempt, setAttempt] = useState(0)

  useEffect(() => {
    if (loading || !user) return
    let stopped = false
    let timer: ReturnType<typeof setTimeout> | undefined
    const poll = async () => {
      try {
        const r = await api.practice.result(practiceId)
        if (stopped) return
        setResult(r)
        setError(null)
        if (!isRunning(r)) return
      } catch (e) {
        if (stopped) return
        setError(e)
        if (e instanceof ApiError && e.status < 500 && e.status !== 401) return
      }
      timer = setTimeout(() => void poll(), POLL_MS)
    }
    void poll()
    return () => {
      stopped = true
      clearTimeout(timer)
    }
  }, [practiceId, loading, user, attempt])

  // 내 결과는 기존 예매 내역 API로 읽는다. 연습 회차 것만 센다
  const sessionId = result?.sessionId
  const running = result ? isRunning(result) : true
  useEffect(() => {
    if (!user || sessionId === undefined) return
    let stale = false
    api
      .reservations(0, undefined, 50)
      .then((d) => !stale && setMine(d.items.filter((r) => r.sessionId === sessionId && r.status === 'CONFIRMED')))
      .catch(() => !stale && setMine(null))
    return () => {
      stale = true
    }
  }, [user, sessionId, running])

  if (!loading && !user) return <LoginRequired />
  if (error && !result) {
    if (error instanceof ApiError && error.status === 404) {
      return <ResultPanel tone="gray" mark="?" title="연습 결과가 없어요" desc={'보존 시간이 지났거나 다른 사용자의 연습이에요.\n새로 시작해 보세요.'} primary={{ label: '공연 목록으로', to: '/performances' }} />
    }
    return <ErrorPanel error={error} onRetry={() => { setError(null); setAttempt(attempt + 1) }} />
  }
  if (!result) return <p role="status">연습 결과를 불러오는 중</p>

  const rec = practiceStore.forSession(user?.id, result.sessionId)
  const rows = resultRows(result, rec?.myPosition ?? null)
  const performanceId = rec?.performanceId
  const seatCount = mine?.reduce((n, r) => n + r.seatIds.length, 0) ?? 0
  const stop = async () => {
    try {
      await api.practice.stop(practiceId)
    } catch {
      // 이미 정리됐으면 그대로 나간다
    }
    practiceStore.clearCurrent()
    navigate(performanceId ? `/performances/${performanceId}` : '/performances')
  }

  return (
    <section className="practice-result">
      <div className="page-head">
        <h1>연습 결과</h1>
        <Badge tone={isRunning(result) ? 'warn' : 'success'}>{STATUS_TEXT[result.status]}</Badge>
      </div>
      <p className="practice-notice" role="note">{PRACTICE_NOTICE}</p>
      {isRunning(result) && <p role="status" className="hint">연습이 진행 중이에요. 수치는 {POLL_MS / 1000}초마다 갱신돼요.</p>}
      <dl className="practice-stats">
        {rows.map((r) => (
          <div key={r.label} className={r.tone === 'danger' ? 'danger' : undefined}>
            <dt>{r.label}</dt>
            <dd>{r.value}</dd>
          </div>
        ))}
      </dl>
      <p className="hint">점유·좌석·초과 판매 수치는 봇 {result.bots.planned.toLocaleString()}명이 확정한 주문 기준이에요. 봇 주문 {result.orders.confirmed.toLocaleString()}건 확정, {result.orders.failed.toLocaleString()}건 실패.</p>
      <p className="practice-mine">{mine === null ? '내 예매는 예매 내역에서 확인해 주세요.' : `내 예매 ${mine.length}건 · ${seatCount}석`}</p>
      <div className="practice-actions">
        {performanceId !== undefined && <Link className="btn btn-primary" to={`/performances/${performanceId}/practice`}>다시 연습</Link>}
        <Link className="btn" to="/reservations">예매 내역 보기</Link>
        <button type="button" className="btn" onClick={() => void stop()}>연습 종료</button>
      </div>
    </section>
  )
}
