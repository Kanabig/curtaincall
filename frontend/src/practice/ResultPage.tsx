import { useEffect, useState } from 'react'
import { Link, useLocation } from 'react-router-dom'
import { api } from '../api'
import { ApiError } from '../api/client'
import type { MyResult, RoundSummary } from '../api/types'
import { OUTCOME_VIEW, formatMs, loadRoundId, myRank, reactionMillis, resultKind, stages, suggestions } from './result'
import { lobbyPath } from './paths'

type State = { kind: 'loading' } | { kind: 'missing' } | { kind: 'error' } | { kind: 'ok'; result: MyResult; summary: RoundSummary | null }

export default function ResultPage() {
  const { search } = useLocation()
  const roundId = loadRoundId(search)
  const [state, setState] = useState<State>(roundId == null ? { kind: 'missing' } : { kind: 'loading' })

  useEffect(() => {
    if (roundId == null) return
    let alive = true
    ;(async () => {
      try {
        const result = await api.rounds.myResult(roundId)
        // 요약은 보조 정보라 실패해도 내 결과는 보여 준다
        const summary = await api.rounds.summary(roundId).catch(() => null)
        if (alive) setState({ kind: 'ok', result, summary })
      } catch (e) {
        if (alive) setState({ kind: e instanceof ApiError && e.status === 404 ? 'missing' : 'error' })
      }
    })()
    return () => {
      alive = false
    }
  }, [roundId])

  if (state.kind === 'loading') return <p className="hint" role="status">결과를 불러오는 중이에요.</p>
  if (state.kind === 'error') return <p className="hint" role="alert">결과를 불러오지 못했어요. 잠시 뒤 다시 열어 주세요.</p>
  if (state.kind === 'missing') {
    return (
      <section className="card">
        <h1>아직 볼 결과가 없어요</h1>
        <p>대기열에 들어가지 않았거나 라운드 결과가 아직 정리되지 않았어요.</p>
        <Link className="btn btn-primary" to={lobbyPath}>다음 라운드 참가</Link>
      </section>
    )
  }

  const { result: r, summary: s } = state
  const view = OUTCOME_VIEW[r.outcome]
  const rank = myRank(s)
  const react = reactionMillis(r)
  const kind = resultKind(r)
  const tips = suggestions(r, s)
  return (
    <div className="result">
      <section className="card" aria-live="polite">
        <div aria-hidden="true">{view.mark}</div>
        <h1>{kind === 'joinedOnly' ? '참가만 하고 대기열에는 들어가지 않았어요' : view.title}</h1>
        <p>{kind === 'joinedOnly' ? '오픈 뒤 대기열에 들어가야 좌석을 고를 수 있어요.' : view.desc}</p>
        {r.outcome === 'CONFIRMED' && (
          <p>{rank != null ? `확정 순위 ${rank}위` : '확정 순위 밖이에요'}{s ? ` · 참가자 ${s.userCount + s.botCount}명 중` : ''}</p>
        )}
      </section>
      {kind === 'played' && (
        <section className="card">
          <strong>단계별 걸린 시간</strong>
          <dl>
            {stages(r).map((st) => (
              <div key={st.label}><dt>{st.label}</dt><dd>{formatMs(st.ms)}</dd></div>
            ))}
          </dl>
          {s?.botReaction && (
            <p>
              입장 뒤 첫 시도까지 {formatMs(react)} · 봇 중앙값 {formatMs(s.botReaction.median)}, 느린 쪽 10% {formatMs(s.botReaction.p90)}
            </p>
          )}
          <dl>
            <div><dt>좌석 시도</dt><dd>{r.holdAttempts}번</dd></div>
            <div><dt>놓친 좌석</dt><dd>{r.holdConflicts}번</dd></div>
            <div><dt>환불</dt><dd>{r.outcome === 'REFUNDED' ? '1건' : '0건'}</dd></div>
          </dl>
        </section>
      )}
      <section className="card">
        <strong>개선 제안</strong>
        <ul>{tips.map((t) => <li key={t}>{t}</li>)}</ul>
      </section>
      <div>
        <Link className="btn btn-primary" to={lobbyPath}>다음 라운드 참가</Link>
        <Link className="btn" to="/practice">그만하기</Link>
      </div>
    </div>
  )
}
