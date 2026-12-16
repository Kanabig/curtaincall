import { useEffect, useState } from 'react'
import { Link, useLocation } from 'react-router-dom'
import { api } from '../api'
import { ApiError } from '../api/client'
import type { MyResult, RoundSummary } from '../api/types'
import { OUTCOME_VIEW, RESULT_POLL_MS, barWidths, formatMs, loadRoundId, myRank, resultKind, shouldPollResult, stages, suggestions } from './result'
import { lobbyPath } from './paths'

type State = { kind: 'loading' } | { kind: 'missing' } | { kind: 'error' } | { kind: 'ok'; result: MyResult; summary: RoundSummary | null }

const BAR_TONE = ['#FDBA74', '#FB923C', '#C2410C']

export default function ResultPage() {
  const { search } = useLocation()
  const roundId = loadRoundId(search)
  const [tries, setTries] = useState(0)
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
        // 다시 조회하다 실패하면 보고 있던 결과를 남긴다
        if (alive) setState((prev) => (prev.kind === 'ok' ? { ...prev } : { kind: e instanceof ApiError && e.status === 404 ? 'missing' : 'error' }))
      }
    })()
    return () => {
      alive = false
    }
  }, [roundId, tries])

  // 결제 중인 결과는 서버가 다시 모으는 동안 주기적으로 읽는다
  useEffect(() => {
    if (state.kind !== 'ok' || !shouldPollResult(state.result, tries)) return
    const timer = setTimeout(() => setTries((n) => n + 1), RESULT_POLL_MS)
    return () => clearTimeout(timer)
  }, [state, tries])

  if (state.kind === 'loading') return <p className="hint" role="status">결과를 불러오는 중이에요.</p>
  if (state.kind === 'error') return <p className="hint" role="alert">결과를 불러오지 못했어요. 잠시 뒤 다시 열어 주세요.</p>
  if (state.kind === 'missing') {
    return (
      <section className="card result-head">
        <div>
          <h1>아직 볼 결과가 없어요</h1>
          <p className="result-sub">대기열에 들어가지 않았거나 라운드 결과가 아직 정리되지 않았어요. 라운드가 막 끝났다면 몇 초 뒤에 다시 확인해 보세요.</p>
        </div>
        <div className="result-actions">
          <button className="btn" onClick={() => { setState({ kind: 'loading' }); setTries((n) => n + 1) }} disabled={roundId == null}>다시 확인</button>
          <Link className="btn" to="/">그만하기</Link>
          <Link className="btn btn-primary" to={lobbyPath}>다음 라운드 참가</Link>
        </div>
      </section>
    )
  }

  const { result: r, summary: s } = state
  const view = OUTCOME_VIEW[r.outcome]
  const rank = myRank(s)
  const kind = resultKind(r)
  const list = stages(r)
  const widths = barWidths(list)
  const total = s ? s.userCount + s.botCount : null
  let headline = view.title
  if (kind === 'joinedOnly') headline = '참가만 하고 대기열에는 들어가지 않았어요'
  else if (r.outcome === 'CONFIRMED' && rank != null && total) headline = `${total}명 중 ${rank}번째로 결제를 마쳤어요`
  const outOfTop = r.outcome === 'CONFIRMED' && rank == null && s != null
  const sub0 = kind === 'joinedOnly' ? '오픈 뒤 대기열에 들어가야 좌석을 고를 수 있어요.' : r.outcome === 'CONFIRMED' && r.paymentMillis != null ? `${view.desc} 결제에 ${formatMs(r.paymentMillis)} 걸렸어요.` : view.desc
  const sub = outOfTop ? `${sub0} 확정 순위는 상위 ${s.top.length}위 안에 없어요.` : sub0
  return (
    <div className="result">
      <section className="card result-head" aria-live="polite">
        <div>
          <span className={`result-badge result-${r.outcome.toLowerCase()}`}>{kind === 'joinedOnly' ? '참가만 함' : view.mark}</span>
          <h1>{headline}</h1>
          <p className="result-sub">{sub}</p>
        </div>
        <div className="result-actions">
          <Link className="btn" to="/">그만하기</Link>
          <Link className="btn btn-primary" to={lobbyPath}>다음 라운드 참가</Link>
        </div>
      </section>
      {kind === 'played' && (
        <div className="result-cols">
          <section className="card">
            <strong>단계별 걸린 시간</strong>
            <div className="result-bars">
              {list.map((st, i) => (
                <div key={st.label} className="result-bar-row">
                  <span>{st.label}</span>
                  <div className="result-track"><div style={{ width: `${widths[i]}%`, background: BAR_TONE[i] }} /></div>
                  <span className="result-ms">{formatMs(st.ms)}</span>
                </div>
              ))}
            </div>
            <span className="result-note">
              서버에 남은 기록 기준이에요.
              {s?.botReaction && ` 참고로 봇 반응 간격(봇마다 한 번 정해 대기와 시도 사이에 쓰는 값)의 중앙값은 ${formatMs(s.botReaction.median)}이에요.`}
            </span>
          </section>
          <section className="card">
            <strong>이번 라운드 기록</strong>
            <dl className="lobby-rules">
              <div><dt>좌석 시도</dt><dd>{r.holdAttempts}번</dd></div>
              <div><dt>먼저 잡혀서 놓친 좌석</dt><dd>{r.holdConflicts}번</dd></div>
              <div><dt>환불된 결제</dt><dd>{r.outcome === 'REFUNDED' ? '1건' : '0건'}</dd></div>
            </dl>
          </section>
        </div>
      )}
      <section className="card">
        <strong>다음에 해 볼 것</strong>
        <ul>{suggestions(r).map((t) => <li key={t}>{t}</li>)}</ul>
      </section>
    </div>
  )
}
