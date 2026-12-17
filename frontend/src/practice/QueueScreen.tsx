import { Link } from 'react-router-dom'
import type { QueueEntry } from '../api/types'
import { etaLabel, queueProgress } from '../queueView'
import { remainingSeconds } from '../seatGrid'
import { formatOpenCountdown, slotLabel } from '../sessionCards'
import type { LobbyState } from './lobby'
import { lobbyPath, resultPath } from './paths'
import { NO_CLOCK, RELEASED_DESC, RELEASED_TITLE, remainingLine, resultReady, type RoundClock } from './releaseView'

export type QueueViewState =
  | { kind: 'loading' }
  | { kind: 'closed'; opensAt: number }
  | { kind: 'soldOut' }
  | { kind: 'suspended' }
  | { kind: 'dropped' }
  | { kind: 'expired' }
  | { kind: 'unavailable' }
  | { kind: 'released' }
  | { kind: 'releaseWait' }
  | { kind: 'releaseOver' }
  | { kind: 'queue'; entry: Extract<QueueEntry, { status: 'WAITING' | 'SOLD_OUT' }> }

const CIRCLE = 2 * Math.PI * 104

interface Props {
  view: QueueViewState
  error: string | null
  initialAhead: number
  now: number
  title?: string
  clock?: RoundClock
  onCancel: () => void
  onReenter: () => void
  onTakeSeat?: () => void
  /** '대기실로'가 대기실에 넘기는 회차. 오픈 전 화면은 넘기지 않는다 */
  sessionId?: string
}

export default function QueueScreen({ view, error, initialAhead, now, title, clock = NO_CLOCK, onCancel, onReenter, onTakeSeat, sessionId }: Props) {
  const entry = view.kind === 'queue' ? view.entry : null
  const timeLine = remainingLine(clock, now)
  const toResult = resultReady(clock.phase) ? <Link className="btn btn-primary" to={resultPath}>결과 보기</Link> : null
  const toLobby = <Link className="btn" to={lobbyPath}>대기실로</Link>
  // 회차를 넘겨, 대기실이 같은 대기열로 곧바로 되돌려 보내지 않게 한다. 오픈 전 화면은 오픈 때 자동으로 들어가야 해서 toLobby를 쓴다
  const blocked: LobbyState = { blockedSessionId: sessionId }
  const toLobbyStay = <Link className="btn" to={lobbyPath} state={blocked}>대기실로</Link>
  return (
    <div className="queue-page">
      {title && <p className="queue-session">{title}</p>}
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
            secondary={toLobby}
          />
        )}
        {entry?.status === 'WAITING' && (
          <>
            <h1>잠시만 기다려 주세요</h1>
            <Ring progress={queueProgress(initialAhead, entry.ahead)} ahead={entry.ahead} />
            <div className="queue-tiles">
              <div><span>예상 입장</span><strong>{etaLabel(entry.etaSeconds)}</strong></div>
              <div><span>내 순번</span><strong>{entry.position.toLocaleString()}번째</strong></div>
            </div>
            <p className="hint">이 창을 닫지 말고 기다려 주세요. 차례가 되면 좌석 선택으로 넘어가요. 한동안 응답이 없으면 대기에서 빠져요.</p>
            <button type="button" className="btn btn-block" onClick={onCancel}>대기 취소</button>
          </>
        )}
        {entry?.status === 'SOLD_OUT' && (
          <StateCard
            tone="neutral"
            mark="—"
            title="지금은 매진이에요"
            desc={'취소표가 나오면 순서대로 다시 입장해요.\n이 창을 열어 두면 순번이 유지돼요.'}
            info={[`내 대기 순서 ${entry.position.toLocaleString()}번째`, timeLine].filter(Boolean).join(' · ')}
            primary={toResult ?? <button type="button" className="btn" onClick={onCancel}>대기 취소</button>}
            secondary={toResult ? <button type="button" className="btn" onClick={onCancel}>대기 취소</button> : undefined}
          />
        )}
        {view.kind === 'released' && (
          <StateCard
            tone="warn"
            mark="★"
            title={RELEASED_TITLE}
            desc={RELEASED_DESC}
            primary={<button type="button" className="btn btn-primary" onClick={onTakeSeat}>좌석 고르러 가기</button>}
          />
        )}
        {view.kind === 'releaseWait' && (
          <StateCard
            tone="warn"
            mark="◷"
            title="취소표를 기다리고 있어요"
            desc={'좌석이 풀리면 바로 좌석 선택으로 넘어가요.\n이 창을 열어 두세요.'}
            info={timeLine ?? undefined}
            primary={toLobbyStay}
          />
        )}
        {view.kind === 'releaseOver' && (
          <StateCard
            tone="neutral"
            mark="—"
            title="취소표 구간이 끝났어요"
            desc={'이번에는 풀린 좌석에 들어가지 못했어요.\n다음 라운드는 대기실에서 기다려 주세요.'}
            // 회차가 닫힌 것을 먼저 알면 시계가 아직 취소표 구간일 수 있다. 결과가 덜 모였으면 결과 화면이 다시 확인하게 한다
            primary={<Link className="btn btn-primary" to={resultPath}>결과 보기</Link>}
            secondary={toLobbyStay}
          />
        )}
        {view.kind === 'soldOut' && (
          <StateCard
            tone="neutral"
            mark="—"
            title="이미 매진됐어요"
            desc={'좌석이 모두 팔려 지금은 대기열에 들어갈 수 없어요.\n취소표 구간에는 대기실에서 다시 시도할 수 있어요.'}
            info={timeLine ?? undefined}
            primary={toResult ?? toLobbyStay}
            secondary={toResult ? toLobbyStay : undefined}
          />
        )}
        {view.kind === 'suspended' && (
          <StateCard
            tone="danger"
            mark="!"
            title="이 라운드는 끝났어요"
            desc={'더 이상 좌석을 받지 않아요.\n대기실에서 다음 라운드를 기다려 주세요.'}
            primary={toLobbyStay}
          />
        )}
        {view.kind === 'expired' && (
          <StateCard
            tone="danger"
            mark="!"
            title="입장 시간이 지났어요"
            desc={'좌석 선택이나 결제 중이었다면 잡아 둔 좌석은 풀렸어요.\n연습이라 결제된 금액은 없어요. 다시 대기열에 들어가 주세요.'}
            primary={<button type="button" className="btn btn-primary" onClick={onReenter}>대기열 다시 들어가기</button>}
            secondary={toLobbyStay}
          />
        )}
        {view.kind === 'dropped' && (
          <StateCard
            tone="neutral"
            mark="↺"
            title="대기열에서 빠졌어요"
            desc={'한동안 이 창을 떠나 있어 순번이 사라졌어요.\n다시 들어가면 맨 뒤에서 기다려요.'}
            primary={<button type="button" className="btn btn-primary" onClick={onReenter}>대기열 다시 들어가기</button>}
            secondary={toLobbyStay}
          />
        )}
        {view.kind === 'unavailable' && (
          <StateCard
            tone="danger"
            mark="!"
            title="지금은 대기열에 들어갈 수 없어요"
            desc={'잠시 후 다시 시도해 주세요.\n이미 좌석을 고르던 분은 그대로 진행할 수 있어요.'}
            primary={<button type="button" className="btn btn-primary" onClick={onReenter}>다시 시도</button>}
            secondary={toLobbyStay}
          />
        )}
      </section>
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
