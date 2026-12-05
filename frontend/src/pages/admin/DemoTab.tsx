import { useEffect, useState, type FormEvent } from 'react'
import { useSearchParams } from 'react-router-dom'
import { api } from '../../api'
import { ApiError } from '../../api/client'
import type { PerformanceItem, PracticeConfig, PracticeReaction, PracticeResult, PracticeSettings } from '../../api/types'
import { Badge, Button, Field } from '../../components/ui'
import { DEMO_NOTICE, REACTIONS, REACTION_LABEL, addRecent, clamp, isRunning, loadRecent, removeRecent, resultRows, type RecentDemo } from '../../demo'
import { adminErrorMessage } from './errorMessage'
import { allPerformances } from './performances'

const POLL_MS = 2000
const STATUS_TEXT = { COUNTDOWN: '오픈 대기', RUNNING: '진행 중', FINISHED: '종료' } as const

/** 시연 봇을 시작하고 진행·결과를 본다. 시연 스택에서만 봇이 떠 있다 */
export default function DemoTab() {
  const [params, setParams] = useSearchParams()
  const practiceId = params.get('practice')
  const [list, setList] = useState<PerformanceItem[]>([])
  const [config, setConfig] = useState<PracticeConfig | null>(null)
  const [form, setForm] = useState<PracticeSettings | null>(null)
  const [perfId, setPerfId] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [recent, setRecent] = useState<RecentDemo[]>(() => loadRecent())

  // 시연 탭을 다시 열면 가장 최근 시연의 결과를 연다. 처음 한 번만
  useEffect(() => {
    if (!practiceId && recent[0]) setParams({ practice: recent[0].id }, { replace: true })
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  useEffect(() => {
    allPerformances().then(setList, (e) => setError(adminErrorMessage(e)))
    api.practice.config().then(
      (c) => {
        setConfig(c)
        setForm(c.defaults)
      },
      (e) => setError(adminErrorMessage(e)),
    )
  }, [])

  const set = <K extends keyof PracticeSettings>(k: K, v: PracticeSettings[K]) => form && setForm({ ...form, [k]: v })

  async function start(e: FormEvent) {
    e.preventDefault()
    if (!config || !form || !perfId) return
    setBusy(true)
    setError(null)
    try {
      const body = { ...form, bots: clamp(form.bots, config.maxBots), countdownSeconds: clamp(form.countdownSeconds, config.maxCountdownSeconds) }
      const r = await api.practice.start(Number(perfId), body)
      const name = list.find((p) => String(p.id) === perfId)?.name ?? `공연 ${perfId}`
      setRecent(addRecent({ id: r.practiceId, name, startedAt: new Date().toISOString() }))
      setParams({ practice: r.practiceId })
    } catch (err) {
      setError(adminErrorMessage(err))
    } finally {
      setBusy(false)
    }
  }

  return (
    <div className="demo">
      <p className="demo-notice" role="note">
        <strong>{DEMO_NOTICE}</strong> 대기열, 좌석 점유, 결제까지 일반 예매와 같은 경로로 처리돼요. 만든 회차는 일반 회차라 아래 링크로 직접 예매에 참여할 수 있어요.
      </p>
      {error && <p role="alert" className="error">{error}</p>}
      {practiceId ? (
        <>
          <DemoResult
            key={practiceId}
            practiceId={practiceId}
            onClose={() => setParams({})}
            onGone={() => {
              setRecent(removeRecent(practiceId))
              setParams({}, { replace: true })
            }}
          />
          <RecentList items={recent} current={practiceId} onOpen={(id) => setParams({ practice: id })} />
        </>
      ) : (
        config &&
        form && (
          <>
          <RecentList items={recent} current={null} onOpen={(id) => setParams({ practice: id })} />
          <form className="demo-form card" onSubmit={start}>
            <label className="perf-select">
              판매 공연
              <select value={perfId} onChange={(e) => setPerfId(e.target.value)} required>
                <option value="">공연을 선택하세요</option>
                {list.map((p) => (
                  <option key={p.id} value={p.id}>{p.name} ({p.startDate})</option>
                ))}
              </select>
            </label>
            <Field label={`봇 수 (최대 ${config.maxBots.toLocaleString('ko-KR')}명)`} type="number" inputMode="numeric" min={1} max={config.maxBots} value={form.bots} onChange={(e) => set('bots', Number(e.target.value))} />
            <Field label={`오픈까지 카운트다운 (초, 최대 ${config.maxCountdownSeconds}초)`} type="number" inputMode="numeric" min={1} max={config.maxCountdownSeconds} value={form.countdownSeconds} onChange={(e) => set('countdownSeconds', Number(e.target.value))} />
            <fieldset className="plain demo-reaction">
              <legend>봇 반응 속도</legend>
              {REACTIONS.map((r: PracticeReaction) => (
                <label key={r} className="radio">
                  <input type="radio" name="reaction" value={r} checked={form.reaction === r} onChange={() => set('reaction', r)} />
                  {REACTION_LABEL[r]}
                </label>
              ))}
            </fieldset>
            <p className="hint">상한을 넘는 값은 상한으로 줄어요. 좌석 수는 공연장 배치를 따라요.</p>
            <Button type="submit" variant="primary" disabled={busy || !perfId}>{busy ? '시작하는 중' : '시연 시작'}</Button>
          </form>
          </>
        )
      )}
    </div>
  )
}

function RecentList({ items, current, onOpen }: { items: RecentDemo[]; current: string | null; onOpen: (id: string) => void }) {
  if (items.length === 0) return null
  return (
    <section className="demo-recent" aria-label="최근 시연">
      <h3>최근 시연</h3>
      <ul>
        {items.map((r) => (
          <li key={r.id}>
            <button type="button" className="demo-recent-item" aria-current={r.id === current ? 'true' : undefined} onClick={() => onOpen(r.id)}>
              <span className="demo-recent-name">{r.name}</span>
              <time dateTime={r.startedAt}>{new Date(r.startedAt).toLocaleString('ko-KR', { month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit' })}</time>
            </button>
          </li>
        ))}
      </ul>
    </section>
  )
}

function DemoResult({ practiceId, onClose, onGone }: { practiceId: string; onClose: () => void; onGone: () => void }) {
  const [result, setResult] = useState<PracticeResult | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [stopping, setStopping] = useState(false)

  useEffect(() => {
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
        if (e instanceof ApiError && e.status === 404) {
          onGone()
          return
        }
        setError(adminErrorMessage(e))
      }
      timer = setTimeout(() => void poll(), POLL_MS)
    }
    void poll()
    return () => {
      stopped = true
      clearTimeout(timer)
    }
    // onGone은 부모 렌더마다 새로 만들어지므로 의존성에서 뺀다
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [practiceId])

  async function stop() {
    setStopping(true)
    try {
      await api.practice.stop(practiceId)
      onClose()
    } catch (e) {
      setError(adminErrorMessage(e))
      setStopping(false)
    }
  }

  if (!result) return error ? <p role="alert" className="error">{error}</p> : <p role="status">시연 결과를 불러오는 중</p>
  const running = isRunning(result)
  const n = (v: number) => v.toLocaleString('ko-KR')
  return (
    <section className="demo-result" aria-label="시연 결과">
      <div className="page-head">
        <h2>시연 결과</h2>
        <Badge tone={running ? 'warn' : 'success'}>{STATUS_TEXT[result.status]}</Badge>
      </div>
      {error && <p role="alert" className="error">{error}</p>}
      {running && <p role="status" className="hint">진행 중이에요. 수치는 {POLL_MS / 1000}초마다 갱신돼요.</p>}
      <dl className="demo-stats">
        {resultRows(result).map((r) => (
          <div key={r.label} className={r.tone === 'danger' ? 'danger' : undefined}>
            <dt>{r.label}</dt>
            <dd>{r.value}</dd>
          </div>
        ))}
      </dl>
      <p className="hint">봇 {n(result.bots.planned)}명 중 {n(result.bots.entered)}명 진입, {n(result.bots.admitted)}명 입장, {n(result.bots.finished)}명 종료. 봇 주문 {n(result.orders.confirmed)}건 확정, {n(result.orders.failed)}건 실패.</p>
      <div className="demo-actions">
        {running ? (
          <a className="btn btn-primary" href={`/sessions/${result.sessionId}/queue`} target="_blank" rel="noopener">이 회차로 예매 참여 (새 탭)</a>
        ) : (
          <p className="hint">종료된 시연이에요. 회차는 중지돼 예매에 참여할 수 없어요.</p>
        )}
        <Button type="button" onClick={() => void stop()} disabled={stopping}>{running ? '중단하고 회차 중지' : '시연 종료(회차 중지)'}</Button>
        <Button type="button" onClick={onClose}>새 시연</Button>
      </div>
    </section>
  )
}
