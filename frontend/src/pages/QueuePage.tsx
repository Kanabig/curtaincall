import { useEffect, useState } from 'react'
import { Link, useLocation, useNavigate, useParams } from 'react-router-dom'
import { api } from '../api'
import { ApiError, errorMessage } from '../api/client'
import type { QueueEntry } from '../api/types'
import { useAuth } from '../auth'
import { Modal } from '../components/Modal'
import { LoginRequired } from '../components/ResultPanel'
import { entryTokens } from '../entryToken'
import { practiceStore } from '../practice'
import { isTerminalQueueError, retryDelay } from '../queuePolling'
import { etaLabel, queueProgress } from '../queueView'
import { remainingSeconds } from '../seatGrid'
import { formatOpenCountdown, slotLabel } from '../sessionCards'
import { useSessionTitle } from '../sessionInfo'

type View =
  | { kind: 'loading' }
  | { kind: 'closed'; opensAt: number }
  | { kind: 'soldOut' }
  | { kind: 'suspended' }
  | { kind: 'dropped' }
  | { kind: 'expired' }
  | { kind: 'unavailable' }
  | { kind: 'queue'; entry: Extract<QueueEntry, { status: 'WAITING' | 'SOLD_OUT' }> }

const CIRCLE = 2 * Math.PI * 104

export default function QueuePage() {
  const { sessionId = '' } = useParams()
  const { user, loading } = useAuth()
  const navigate = useNavigate()
  const location = useLocation()
  const expiredFromSeat = Boolean((location.state as { expired?: boolean } | null)?.expired)
  const session = useSessionTitle(sessionId)
  const [view, setView] = useState<View>(expiredFromSeat ? { kind: 'expired' } : { kind: 'loading' })
  // 0이면 아직 들어가지 않는다. 입장 시간이 끝나 돌아온 사용자는 버튼을 눌러야 다시 들어간다
  const [attempt, setAttempt] = useState(expiredFromSeat ? 0 : 1)
  const [error, setError] = useState<string | null>(null)
  const [now, setNow] = useState(() => Date.now())
  const [confirm, setConfirm] = useState(false)
  const [initialAhead, setInitialAhead] = useState(0)

  useEffect(() => {
    if (view.kind !== 'closed') return
    const t = setInterval(() => setNow(Date.now()), 1000)
    return () => clearInterval(t)
  }, [view.kind])

  useEffect(() => {
    if (loading || !user || attempt === 0) return
    if (entryTokens.get(sessionId)) {
      navigate(`/sessions/${sessionId}/seats`, { replace: true })
      return
    }
    let stopped = false
    let lastPollAfterMs: number | undefined
    let queued = false
    let reentered = false
    let maxAhead = 0
    let timer: ReturnType<typeof setTimeout> | undefined

    const apply = (entry: QueueEntry) => {
      if (stopped) return
      setError(null)
      if (entry.status === 'ADMITTED') {
        entryTokens.set(sessionId, entry.entryToken, entry.expiresAt)
        navigate(`/sessions/${sessionId}/seats`, { replace: true })
      } else if (entry.status === 'EXPIRED') {
        if (queued || reentered) {
          setView({ kind: 'dropped' })
        } else {
          reentered = true
          void enter()
        }
      } else {
        queued = true
        practiceStore.recordPosition(sessionId, entry.position)
        lastPollAfterMs = entry.pollAfterMs
        if (entry.ahead > maxAhead) {
          maxAhead = entry.ahead
          setInitialAhead(maxAhead)
        }
        setView({ kind: 'queue', entry })
        timer = setTimeout(() => void poll(), entry.pollAfterMs)
      }
    }
    const fail = (e: unknown, entering: boolean) => {
      if (stopped) return
      if (e instanceof ApiError && e.code === 'SALE_NOT_OPENED') {
        const opensAt = Date.parse(String(e.problem.opensAt))
        setView({ kind: 'closed', opensAt })
        // 오픈 시각이 되면 자동으로 다시 진입한다
        timer = setTimeout(() => void enter(), Math.max(1000, opensAt - Date.now()))
        return
      }
      if (e instanceof ApiError && e.code === 'SESSION_SOLD_OUT') {
        // 대기열에 없던 사용자는 매진 중에 들어갈 수 없다. 다시 시도하지 않는다
        setError(null)
        setView({ kind: 'soldOut' })
        return
      }
      if (e instanceof ApiError && e.code === 'SESSION_NOT_ON_SALE') {
        setError(null)
        setView({ kind: 'suspended' })
        return
      }
      if (entering && !queued) {
        // 처음 들어가는 중의 장애는 화면에서 다시 시도하게 한다
        setError(null)
        setView({ kind: 'unavailable' })
        return
      }
      setError(errorMessage(e))
      // 복구할 수 없는 코드가 아니면 순번을 잃지 않으므로 계속 폴링한다.
      // 401은 client가 재발급을 시도하고, 재발급이 실패하면 로그아웃되어 이 effect가 정리된다
      if (!isTerminalQueueError(e)) timer = setTimeout(() => void poll(), retryDelay(lastPollAfterMs))
    }
    async function enter() {
      try {
        apply(await api.enterQueue(sessionId))
      } catch (e) {
        fail(e, true)
      }
    }
    async function poll() {
      try {
        apply(await api.queueStatus(sessionId))
      } catch (e) {
        fail(e, false)
      }
    }
    void enter()
    return () => {
      stopped = true
      clearTimeout(timer)
    }
  }, [sessionId, user, loading, navigate, attempt])

  if (loading) return <p>불러오는 중</p>
  if (!user) return <LoginRequired />

  const back = session ? `/performances/${session.performanceId}` : '/performances'
  const reenter = () => {
    setInitialAhead(0)
    setError(null)
    setView({ kind: 'loading' })
    // 입장 시간 만료 안내(state)를 지워 새로고침해도 다시 보이지 않게 한다
    if (expiredFromSeat) navigate(location.pathname, { replace: true, state: null })
    setAttempt((a) => a + 1)
  }
  const leave = async () => {
    try {
      await api.leaveQueue(sessionId)
    } catch {
      // 폴링을 멈추면 서버가 60초 뒤 정리한다
    }
    navigate(back)
  }

  const entry = view.kind === 'queue' ? view.entry : null
  return (
    <div className="queue-page">
      {session && <p className="queue-session">{session.title}</p>}
      <section className="queue-card">
        {error && <p role="alert" className="error">{error}</p>}
        {view.kind === 'loading' && <h1>대기열에 진입하는 중</h1>}
        {view.kind === 'closed' && (
          <StateCard
            tone="warn"
            mark="◷"
            title={`${slotLabel(new Date(view.opensAt).toISOString())}에 열려요`}
            desc={'열리는 순간 자동으로 대기열에 들어가요.\n미리 기다린다고 순번이 앞서지는 않아요.'}
            big={formatOpenCountdown(remainingSeconds(view.opensAt, now))}
            secondary={<Link className="btn" to={back}>공연 정보로</Link>}
          />
        )}
        {entry?.status === 'WAITING' && (
          <>
            <h1>잠시만 기다려 주세요</h1>
            <Ring progress={queueProgress(initialAhead, entry.ahead)} ahead={entry.ahead} />
            <div className="queue-tiles">
              <div><span>예상 입장</span><strong>{etaLabel(entry.etaSeconds)}</strong></div>
              <div><span>입장 시간(좌석 선택·결제)</span><strong>10분</strong></div>
            </div>
            <p className="hint">이 창을 닫지 말고 기다려 주세요. 차례가 되면 좌석 선택으로 넘어가요. 60초 넘게 응답이 없으면 대기에서 빠져요.</p>
            <button type="button" className="btn btn-block" onClick={() => setConfirm(true)}>대기 취소</button>
          </>
        )}
        {entry?.status === 'SOLD_OUT' && (
          <StateCard
            tone="neutral"
            mark="—"
            title="지금은 매진이에요"
            desc={'취소된 좌석이 생기면 순서대로 다시 입장해요.\n이 창을 열어 두면 순번이 유지돼요.'}
            info={`내 대기 순서 ${entry.position.toLocaleString()}번째`}
            secondary={<button type="button" className="btn" onClick={() => setConfirm(true)}>대기 취소</button>}
            primary={<Link className="btn" to={back}>다른 회차 보기</Link>}
          />
        )}
        {view.kind === 'soldOut' && (
          <StateCard
            tone="neutral"
            mark="—"
            title="매진된 회차예요"
            desc={'이 회차는 좌석이 모두 팔려 새로 대기열에 들어갈 수 없어요.\n다른 회차를 골라 주세요.'}
            primary={<Link className="btn" to={back}>다른 회차 보기</Link>}
          />
        )}
        {view.kind === 'suspended' && (
          <StateCard
            tone="danger"
            mark="!"
            title="판매가 중지된 회차예요"
            desc={'새 좌석 점유를 받지 않아요.\n이미 잡아 둔 좌석과 예매는 그대로예요.'}
            primary={<Link className="btn" to={back}>다른 회차 보기</Link>}
          />
        )}
        {view.kind === 'expired' && (
          <StateCard
            tone="danger"
            mark="!"
            title="입장 시간(10분)이 지났어요"
            desc={'좌석 선택이나 결제 중이었다면 잡아 둔 좌석은 풀렸어요.\n결제된 금액은 없어요. 다시 대기열에 들어가 주세요.'}
            primary={<button type="button" className="btn btn-primary" onClick={reenter}>대기열 다시 들어가기</button>}
            secondary={<Link className="btn" to={back}>공연 정보로</Link>}
          />
        )}
        {view.kind === 'dropped' && (
          <StateCard
            tone="neutral"
            mark="↺"
            title="대기열에서 빠졌어요"
            desc={'1분 넘게 이 창을 떠나 있어 순번이 사라졌어요.\n다시 들어가면 맨 뒤에서 기다려요.'}
            primary={<button type="button" className="btn btn-primary" onClick={reenter}>대기열 다시 들어가기</button>}
            secondary={<Link className="btn" to={back}>공연 정보로</Link>}
          />
        )}
        {view.kind === 'unavailable' && (
          <StateCard
            tone="danger"
            mark="!"
            title="지금은 대기열에 들어갈 수 없어요"
            desc={'잠시 후 다시 시도해 주세요.\n이미 좌석을 고르던 분은 그대로 진행할 수 있어요.'}
            primary={<button type="button" className="btn btn-primary" onClick={reenter}>다시 시도</button>}
          />
        )}
      </section>
      {confirm && (
        <Modal title="대기를 그만둘까요?" role="alertdialog" onClose={() => setConfirm(false)}>
          <p>
            {entry ? `지금 순번(내 앞 ${entry.ahead.toLocaleString()}명)이 사라져요.` : '지금 순번이 사라져요.'} 다시 들어오면 맨 뒤에서 기다려요.
          </p>
          <div className="actions">
            <button type="button" className="btn" onClick={() => setConfirm(false)}>계속 기다리기</button>
            <button type="button" className="btn btn-dark" onClick={() => void leave()}>대기 취소</button>
          </div>
        </Modal>
      )}
    </div>
  )
}

function StateCard(props: {
  tone: 'warn' | 'danger' | 'neutral'
  mark: string
  title: string
  desc: string
  big?: string
  info?: string
  primary?: React.ReactNode
  secondary?: React.ReactNode
}) {
  return (
    <>
      <div className={`state-mark state-mark-${props.tone}`} aria-hidden="true"><span>{props.mark}</span></div>
      <h1 className="pre">{props.title}</h1>
      <p className="pre">{props.desc}</p>
      {props.big && <strong className="queue-big">{props.big}</strong>}
      {props.info && <div className="queue-info">{props.info}</div>}
      {(props.primary || props.secondary) && <div className="actions center">{props.primary}{props.secondary}</div>}
    </>
  )
}

function Ring({ progress, ahead }: { progress: number; ahead: number }) {
  const pct = Math.round(progress * 100)
  return (
    <div className="ring">
      <svg role="img" aria-label={`대기 진행 ${pct}%`} width="240" height="240" viewBox="0 0 240 240">
        <circle cx="120" cy="120" r="104" fill="none" stroke="var(--line)" strokeWidth="16" />
        <circle
          cx="120"
          cy="120"
          r="104"
          fill="none"
          stroke="var(--accent)"
          strokeWidth="16"
          strokeLinecap="round"
          strokeDasharray={`${CIRCLE * progress} ${CIRCLE}`}
          transform="rotate(-90 120 120)"
        />
      </svg>
      <div className="ring-text">
        <span>내 앞</span>
        <strong>{ahead.toLocaleString()}</strong>
        <span>명 대기 중</span>
      </div>
    </div>
  )
}

