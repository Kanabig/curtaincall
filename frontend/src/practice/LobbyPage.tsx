import { useCallback, useEffect, useRef, useState } from 'react'
import { Link, useLocation, useNavigate } from 'react-router-dom'
import { api } from '../api'
import type { LobbyResponse, RoundScale } from '../api/types'
import {
  HEARTBEAT_FAILS_WARN,
  IDLE_STOP_MS,
  adapt,
  formatCountdown,
  formatSeconds,
  isIdle,
  lobbyDelay,
  lobbyErrorKind,
  needsRejoin,
  rejoinCopy,
  remainingMs,
  saveRound,
  saveRules,
  type LobbyInfo,
  type LobbyState,
  type QueueEntryState,
} from './lobby'
import { queuePath } from './paths'
import { saveRoundId } from './result'
import ScalePicker from './ScalePicker'
import { loadScale, saveScale } from './roundScale'
import { usePoll } from '../usePoll'

const ACTIVITY_EVENTS = ['pointerdown', 'keydown', 'touchstart', 'scroll'] as const
/** 크기를 바꾼 뒤 참가하기까지 기다리는 시간. 방향키로 지나가는 크기에는 참가하지 않는다 */
const SWITCH_JOIN_DELAY_MS = 500

export default function LobbyPage() {
  const nav = useNavigate()
  const blockedSessionId = (useLocation().state as LobbyState | null)?.blockedSessionId
  const [info, setInfo] = useState<LobbyInfo | null>(null)
  const [paused, setPaused] = useState(false)
  const [fails, setFails] = useState(0)
  const [now, setNow] = useState(() => Date.now())
  const lastActivity = useRef(0)
  const pausedRef = useRef(false)
  const [scale, setScale] = useState(loadScale)
  // 크기를 바꾸기 전에 보낸 요청의 응답은 버린다
  const scaleRef = useRef(scale)
  const joinDelay = useRef(0)
  // 다음 조회가 참가(join)인지 참가 확인(heartbeat)인지
  const needsJoin = useRef(true)
  const infoRef = useRef<LobbyInfo | null>(null)

  const apply = useCallback(
    (r: LobbyResponse) => {
      if (r.scale !== scaleRef.current) return
      const next = adapt(r, Date.now(), blockedSessionId)
      infoRef.current = next
      setInfo(next)
      if (next.roundId != null) saveRoundId(next.roundId)
      saveRules(next.rules)
      saveRound(r)
      setFails(0)
      if (next.view.kind === 'inRound' && next.sessionId != null) nav(queuePath(next.sessionId), { replace: true })
    },
    [nav, blockedSessionId],
  )

  // 참가와 참가 확인을 한 줄로 보내 응답이 늦어도 겹치지 않는다. 정지 중에는 보내지 않는다
  const poll = useCallback(
    async (alive: () => boolean) => {
      const delay = () => lobbyDelay(infoRef.current, Date.now())
      const fail = (e: unknown) => {
        if (lobbyErrorKind(e) === 'unauthorized') {
          nav('/', { replace: true })
          return null
        }
        setFails((n) => n + 1)
        return delay()
      }
      // 응답을 받은 뒤에 내린다. 버려진 요청(재시작, StrictMode 재마운트) 때문에 참가 전에 확인을 보내지 않는다
      const joined = () => {
        if (scale === scaleRef.current) needsJoin.current = false
      }
      const join = async () => {
        try {
          const r = await api.lobby.join(scale)
          if (!alive()) return null
          joined()
          apply(r)
          return delay()
        } catch (e) {
          if (!alive()) return null
          joined()
          return fail(e)
        }
      }
      if (needsJoin.current) return join()
      if (pausedRef.current) return delay()
      if (isIdle(lastActivity.current, Date.now())) {
        pausedRef.current = true
        setPaused(true)
        return delay()
      }
      try {
        const r = await api.lobby.heartbeat(scale)
        if (!alive()) return null
        apply(r)
        return delay()
      } catch (e) {
        if (!alive()) return null
        return needsRejoin(e) ? join() : fail(e)
      }
    },
    [apply, nav, scale],
  )
  const initialDelay = useCallback(() => joinDelay.current, [])
  const pollNow = usePoll(poll, { initialDelayMs: initialDelay })

  // 사용자 조작 기록
  useEffect(() => {
    lastActivity.current = Date.now()
    const mark = () => {
      lastActivity.current = Date.now()
    }
    ACTIVITY_EVENTS.forEach((ev) => window.addEventListener(ev, mark, { passive: true }))
    return () => ACTIVITY_EVENTS.forEach((ev) => window.removeEventListener(ev, mark))
  }, [])

  // 카운트다운 표시용 시계. 오픈 시각이 지났는데 아직 전이 전이면 1초마다 확인한다.
  useEffect(() => {
    const id = setInterval(() => setNow(Date.now()), 250)
    return () => clearInterval(id)
  }, [])
  const left = info?.saleOpenAt != null ? remainingMs(info.saleOpenAt, now, info.clockOffset) : null
  const opening = !paused && info?.view.kind === 'ready' && left === 0

  function resume() {
    lastActivity.current = Date.now()
    pausedRef.current = false
    setPaused(false)
    needsJoin.current = true
    pollNow()
  }

  function changeScale(next: RoundScale) {
    saveScale(next)
    scaleRef.current = next
    joinDelay.current = SWITCH_JOIN_DELAY_MS
    needsJoin.current = true
    infoRef.current = null
    pausedRef.current = false
    setPaused(false)
    setInfo(null)
    setFails(0)
    setScale(next)
  }

  function leave() {
    pausedRef.current = true
    nav('/')
  }

  const rules = info?.rules
  const kind = info?.view.kind
  const rejoin = info?.view.kind === 'rejoin' ? rejoinCopy(info.view.phase) : null
  let mark = '◷'
  let title = '대기실에 들어가는 중'
  let big = '--:--'
  let desc = ''
  if (paused) {
    mark = 'Ⅱ'
    title = '움직임이 없어 잠시 멈췄어요'
    big = '정지'
    desc = `${IDLE_STOP_MS / 60_000}분 동안 아무 조작이 없으면 라운드 참가를 멈춰요.\n멈춘 동안 봇은 내 자리를 비워 둬요.`
  } else if (rejoin) {
    ;({ title, big, desc } = rejoin)
  } else if (kind === 'ready') {
    title = '오픈까지'
    big = left == null ? '--:--' : formatCountdown(left)
    desc = opening ? '곧 대기열로 이동해요.' : '오픈과 동시에 자동으로 대기열에 들어가요.\n이 화면을 열어 두세요.'
  } else if (kind === 'idleServer') {
    title = '라운드를 준비하고 있어요'
    big = '준비 중'
    desc = '곧 대기실이 열려요.\n이 화면을 열어 두세요.'
  } else if (kind === 'betweenRounds') {
    title = '다음 라운드를 기다리고 있어요'
    big = '대기'
    desc = '지금 라운드가 끝나면 새 대기실이 열려요.\n이 화면을 열어 두세요.'
  }

  return (
    <div className="lobby">
      <section className="card lobby-main" aria-live="polite">
        <ScalePicker value={scale} onChange={changeScale} />
        <div className={paused ? 'lobby-mark paused' : 'lobby-mark'}><span aria-hidden="true">{mark}</span></div>
        <h1>{title}</h1>
        <strong className="lobby-big" role="timer">{big}</strong>
        <p className="lobby-desc">{desc}</p>
        {fails >= HEARTBEAT_FAILS_WARN && !paused && (
          <div role="alert" className="banner banner-danger">연결이 불안정해요. 계속 다시 시도하고 있어요.</div>
        )}
        {paused ? (
          <button className="btn btn-primary lobby-cta" onClick={resume}>다시 참가하기</button>
        ) : rejoin ? (
          <button
            className="btn btn-primary lobby-cta"
            disabled={!rejoin.canEnter}
            onClick={() => {
              if (info?.sessionId == null) return
              const state: QueueEntryState = { releaseWait: info.view.kind === 'rejoin' && info.view.phase === 'RELEASE' }
              nav(queuePath(info.sessionId), { replace: true, state })
            }}
          >
            {rejoin.button}
          </button>
        ) : (
          <button className="btn btn-primary lobby-cta" disabled>{opening ? '오픈 중이에요' : '오픈 전이에요'}</button>
        )}
        <Link to="/" onClick={leave}>나가기</Link>
      </section>
      <aside className="lobby-side">
        <div className="card">
          <strong>이번 라운드</strong>
          <dl className="lobby-rules">
            <div><dt>참가자 / 봇</dt><dd>{info ? `${info.participants}명 / ${info.bots}명` : '-'}</dd></div>
            <div><dt>좌석</dt><dd>{rules ? `${rules.seats.toLocaleString()}석 · 1인 ${rules.maxTickets}매` : '-'}</dd></div>
            <div><dt>좌석 점유 시간</dt><dd>{rules ? formatSeconds(rules.holdSeconds) : '-'}</dd></div>
            <div><dt>입장 후 제한 시간</dt><dd>{rules ? formatSeconds(rules.entrySeconds) : '-'}</dd></div>
          </dl>
        </div>
        <div className="card">
          <strong>연습 포인트</strong>
          <p>오픈 직후 대기열에 들어가고, 차례가 되면 빠르게 좌석을 고르고 결제해요. 남이 먼저 잡은 좌석은 알림과 함께 사라져요.</p>
        </div>
      </aside>
    </div>
  )
}
