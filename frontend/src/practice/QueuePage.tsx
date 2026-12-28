import { useEffect, useMemo, useRef, useState } from 'react'
import { Navigate, useLocation, useNavigate, useParams } from 'react-router-dom'
import { api } from '../api'
import { ApiError, errorMessage, onTokenChange, tokenStore } from '../api/client'
import type { QueueEntry } from '../api/types'
import { Modal } from '../components/Modal'
import { serverNow } from '../serverClock'
import { needsRejoin, roundTitle, serverOffset, sessionScale, type LobbyState, type QueueEntryState } from './lobby'
import { NO_CLOCK, closedWhileWaiting, releaseEnded, releaseRetryMs, type RoundClock } from './releaseView'
import { entryTokens } from '../entryToken'
import { usePoll } from '../usePoll'
import { enterRetryDelay, isTerminalQueueError, pollRetryDelay } from '../queuePolling'
import { lobbyPath, seatPath } from './paths'
import { notifyAdmitted } from './tabNotice'
import QueueScreen, { type QueueViewState } from './QueueScreen'

/** 매진 중 라운드 시계를 받는 주기 */
const RELEASE_CLOCK_MS = 5000

export default function QueuePage() {
  const { sessionId = '' } = useParams()
  const navigate = useNavigate()
  const location = useLocation()
  const expiredFromSeat = Boolean((location.state as { expired?: boolean } | null)?.expired)
  const releaseWait = Boolean((location.state as QueueEntryState | null)?.releaseWait)
  // 취소표 구간이 끝나면 진입 재시도를 멈춘다
  const releaseOver = useRef(false)
  const [signedIn, setSignedIn] = useState(() => tokenStore.get() !== null)
  const [view, setView] = useState<QueueViewState>(expiredFromSeat ? { kind: 'expired' } : { kind: 'loading' })
  // 0이면 아직 들어가지 않는다. 입장 시간이 끝나 돌아온 참가자는 버튼을 눌러야 다시 들어간다
  const [attempt, setAttempt] = useState(expiredFromSeat ? 0 : 1)
  const [error, setError] = useState<string | null>(null)
  const [now, setNow] = useState(() => Date.now())
  const [confirm, setConfirm] = useState(false)
  const [initialAhead, setInitialAhead] = useState(0)
  const [clock, setClock] = useState<RoundClock>(NO_CLOCK)

  // 재발급이 실패해 토큰이 지워지면 입구로 돌려보낸다
  useEffect(() => {
    const off = onTokenChange(() => setSignedIn(tokenStore.get() !== null))
    return () => {
      off()
    }
  }, [])

  useEffect(() => {
    if (view.kind !== 'closed') return
    const t = setInterval(() => setNow(serverNow()), 1000)
    return () => clearInterval(t)
  }, [view.kind])

  // 매진 중에는 라운드 구간이 끝나는 시각을 서버에서 받아 남은 시간과 결과 링크에 쓴다
  const releaseWaiting = view.kind === 'releaseWait'
  const soldOutView = releaseWaiting || view.kind === 'soldOut' || (view.kind === 'queue' && view.entry.status === 'SOLD_OUT')
  const beat = useMemo(() => {
    if (!soldOutView || !signedIn) return null
    return async (alive: () => boolean) => {
      try {
        const r = await api.lobby.heartbeat(sessionScale(sessionId))
        if (!alive()) return null
        setClock({ phase: r.phase, endsAt: r.phaseEndsAt ? Date.parse(r.phaseEndsAt) : null, offset: serverOffset(r.serverTime, Date.now()) })
        if (releaseWaiting && releaseEnded(r, sessionId)) {
          releaseOver.current = true
          setError(null)
          setView({ kind: 'releaseOver' })
        }
      } catch (e) {
        // 시계가 없어도 대기는 계속된다. 다음 주기에 다시 받는다.
        // 참가가 끊겼으면 구간 끝을 알 수 없으므로 다시 참가한다
        if (releaseWaiting && needsRejoin(e)) await api.lobby.join(sessionScale(sessionId)).catch(() => undefined)
      }
      return RELEASE_CLOCK_MS
    }
  }, [soldOutView, releaseWaiting, signedIn, sessionId])
  usePoll(beat)

  useEffect(() => {
    if (!soldOutView) return
    const t = setInterval(() => setNow(Date.now()), 1000)
    return () => clearInterval(t)
  }, [soldOutView])

  useEffect(() => {
    if (!signedIn || attempt === 0) return
    // 취소표 버튼으로 들어온 참가자는 입장하면 바로 좌석 화면으로 가고, 좌석 화면은 취소표 문구를 쓴다
    const toSeats = () => navigate(seatPath(sessionId), { replace: true, state: releaseWait ? { released: true } : null })
    if (entryTokens.get(sessionId)) {
      toSeats()
      return
    }
    releaseOver.current = false
    let waitingRelease = false
    let stopped = false
    let lastPollAfterMs: number | undefined
    let queued = false
    let reentered = false
    let soldOutSeen = false
    let enterRetries = 0
    let maxAhead = 0
    let timer: ReturnType<typeof setTimeout> | undefined

    const apply = (entry: QueueEntry) => {
      if (stopped) return
      enterRetries = 0
      setError(null)
      if (entry.status === 'ADMITTED') {
        entryTokens.set(sessionId, entry.entryToken, entry.expiresAt)
        notifyAdmitted()
        // 매진 대기 중 입장은 취소표다. 알림을 보여 주고 좌석 선택은 누르면 넘어간다
        if (soldOutSeen && !releaseWait) setView({ kind: 'released' })
        else toSeats()
      } else if (entry.status === 'EXPIRED') {
        if (queued || reentered) {
          setView({ kind: 'dropped' })
        } else {
          reentered = true
          void enter()
        }
      } else {
        queued = true
        if (entry.status === 'SOLD_OUT') soldOutSeen = true
        lastPollAfterMs = entry.pollAfterMs
        if (entry.ahead > maxAhead) {
          maxAhead = entry.ahead
          setInitialAhead(maxAhead)
        }
        setView({ kind: 'queue', entry })
        // 다음 조회는 응답을 받은 뒤에만 건다. setInterval이나 요청 없는 타이머 체인은 숨은 탭에서
        // 60초 간격까지 느려져 순번이 지워진다
        timer = setTimeout(() => void poll(), entry.pollAfterMs)
      }
    }
    const fail = (e: unknown, entering: boolean) => {
      if (stopped) return
      // 구간이 끝난 뒤에 도착한 실패는 안내 화면을 덮지 않는다
      if (releaseOver.current && !queued) return
      if (e instanceof ApiError && e.code === 'SALE_NOT_OPENED') {
        const opensAt = Date.parse(String(e.problem.opensAt))
        setNow(serverNow())
        setView({ kind: 'closed', opensAt })
        // 오픈 시각이 되면 자동으로 다시 진입한다
        timer = setTimeout(() => void enter(), Math.max(1000, opensAt - serverNow()))
        return
      }
      if (e instanceof ApiError && e.code === 'SESSION_SOLD_OUT') {
        // 대기열에 없던 참가자는 매진 중에 들어갈 수 없다. 다시 시도하지 않는다
        setError(null)
        if (releaseWait && !queued) {
          // 취소표가 아직 풀리지 않았다. 풀릴 때까지 다시 들어가 본다
          waitingRelease = true
          setView({ kind: 'releaseWait' })
          timer = setTimeout(() => void enter(), releaseRetryMs())
          return
        }
        setView({ kind: 'soldOut' })
        return
      }
      if (e instanceof ApiError && closedWhileWaiting(e.code, releaseWait, queued)) {
        releaseOver.current = true
        setError(null)
        setView({ kind: 'releaseOver' })
        return
      }
      if (e instanceof ApiError && e.code === 'SESSION_NOT_ON_SALE') {
        setError(null)
        setView({ kind: 'suspended' })
        return
      }
      if (waitingRelease && !queued && !isTerminalQueueError(e)) {
        // 일시 오류는 다음 주기에 이어 간다
        timer = setTimeout(() => void enter(), releaseRetryMs())
        return
      }
      if (entering && !queued) {
        const delay = enterRetryDelay(e, enterRetries)
        if (delay !== null) {
          enterRetries += 1
          timer = setTimeout(() => void enter(), delay)
          return
        }
        setError(null)
        setView({ kind: 'unavailable' })
        return
      }
      setError(errorMessage(e))
      // 복구할 수 없는 코드가 아니면 순번을 잃지 않으므로 계속 폴링한다
      if (!isTerminalQueueError(e)) timer = setTimeout(() => void poll(), pollRetryDelay(e, lastPollAfterMs))
    }
    async function enter() {
      if (releaseOver.current && !queued) return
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
  }, [sessionId, signedIn, navigate, attempt, releaseWait])

  if (!signedIn) return <Navigate to="/" replace />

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
      // 폴링을 멈추면 서버가 알아서 정리한다
    }
    // 대기를 그만두면 이 회차 대기열로는 자동으로 돌려보내지 않는다. 대기실의 버튼으로 다시 들어온다
    const state: LobbyState = { blockedSessionId: sessionId }
    navigate(lobbyPath, { state })
  }

  const ahead = view.kind === 'queue' ? view.entry.ahead : null
  return (
    <>
      <QueueScreen
        view={view}
        error={error}
        initialAhead={initialAhead}
        now={now}
        title={roundTitle(sessionId)}
        sessionId={sessionId}
        clock={clock}
        onTakeSeat={() => navigate(seatPath(sessionId), { replace: true, state: { released: true } })}
        onCancel={() => setConfirm(true)}
        onReenter={reenter}
      />
      {confirm && (
        <Modal title="대기를 그만둘까요?" role="alertdialog" onClose={() => setConfirm(false)}>
          <p>
            {ahead !== null ? `지금 순번(내 앞 ${ahead.toLocaleString()}명)이 사라져요.` : '지금 순번이 사라져요.'} 대기실로 돌아가고, 다시 들어오면 맨 뒤에서 기다려요.
          </p>
          <div className="actions">
            <button type="button" className="btn" onClick={() => setConfirm(false)}>계속 기다리기</button>
            <button type="button" className="btn btn-dark" onClick={() => void leave()}>대기 취소</button>
          </div>
        </Modal>
      )}
    </>
  )
}
