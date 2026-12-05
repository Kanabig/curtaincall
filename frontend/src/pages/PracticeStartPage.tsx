import { useEffect, useState, type FormEvent } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { api } from '../api'
import { errorMessage } from '../api/client'
import type { PracticeConfig, PracticeReaction, PracticeSettings } from '../api/types'
import { useAuth } from '../auth'
import { LoginRequired, ResultPanel } from '../components/ResultPanel'
import { Field } from '../components/ui'
import { PRACTICE_NOTICE, REACTIONS, REACTION_LABEL, clampSettings, practiceStore } from '../practice'

type Load = { kind: 'loading' } | { kind: 'off' } | { kind: 'ready'; config: PracticeConfig; name: string | null }

export default function PracticeStartPage() {
  const { id = '' } = useParams()
  const { user, loading } = useAuth()
  const navigate = useNavigate()
  const [load, setLoad] = useState<Load>({ kind: 'loading' })
  const [form, setForm] = useState<PracticeSettings | null>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    if (loading || !user) return
    let stale = false
    api.practice
      .config()
      .then(async (config) => {
        const name = await api
          .performance(id)
          .then((p) => p.name)
          .catch(() => null)
        if (stale) return
        setForm(clampSettings(config.defaults, config))
        setLoad({ kind: 'ready', config, name })
      })
      .catch(() => !stale && setLoad({ kind: 'off' }))
    return () => {
      stale = true
    }
  }, [id, loading, user])

  if (loading) return <p>불러오는 중</p>
  if (!user) return <LoginRequired />
  if (load.kind === 'off') {
    return <ResultPanel tone="gray" mark="—" title="연습 기능을 쓸 수 없어요" desc="연습 봇이 꺼져 있거나 연결되지 않았어요." primary={{ label: '공연 정보로', to: `/performances/${id}` }} />
  }
  if (load.kind === 'loading' || !form) return <p role="status">불러오는 중</p>
  const { config, name } = load
  const set = <K extends keyof PracticeSettings>(k: K, v: PracticeSettings[K]) => setForm({ ...form, [k]: v })
  const num = (k: 'bots' | 'seats' | 'countdownSeconds') => (e: { target: { value: string } }) => set(k, Number(e.target.value))

  const submit = async (e: FormEvent) => {
    e.preventDefault()
    setBusy(true)
    setError(null)
    try {
      const body = clampSettings(form, config)
      const r = await api.practice.start(Number(id), body)
      practiceStore.start({
        userId: user.id,
        practiceId: r.practiceId,
        sessionId: r.sessionId,
        performanceId: Number(id),
        expiresAt: Date.now() + config.retentionMinutes * 60_000,
      })
      navigate(`/sessions/${r.sessionId}/queue`)
    } catch (err) {
      setError(errorMessage(err))
      setBusy(false)
    }
  }

  return (
    <form className="practice card" onSubmit={submit}>
      <p><Link to={`/performances/${id}`}>← 공연 정보</Link></p>
      <h1>티켓팅 연습</h1>
      {name && <p className="practice-target">{name}</p>}
      <p className="practice-notice" role="note"><strong>{PRACTICE_NOTICE}</strong> 대기열, 좌석 점유, 결제, 취소·환불, 확인 메일이 실제 예매와 같은 경로로 처리돼요. 연습 회차는 목록에 나오지 않고 {config.retentionMinutes}분 뒤 지워져요.</p>

      <Field label={`봇 수 (최대 ${config.maxBots.toLocaleString()}명)`} type="number" inputMode="numeric" min={1} max={config.maxBots} value={form.bots} onChange={num('bots')} />
      <Field label={`좌석 수 (최대 ${config.maxSeats.toLocaleString()}석)`} type="number" inputMode="numeric" min={1} max={config.maxSeats} value={form.seats} onChange={num('seats')} hint="봇이 많고 좌석이 적을수록 경쟁이 심해요." />
      <Field label={`오픈까지 카운트다운 (초, 최대 ${config.maxCountdownSeconds}초)`} type="number" inputMode="numeric" min={1} max={config.maxCountdownSeconds} value={form.countdownSeconds} onChange={num('countdownSeconds')} />
      <fieldset className="practice-reaction">
        <legend>봇 반응 속도</legend>
        {REACTIONS.map((r: PracticeReaction) => (
          <label key={r} className="radio">
            <input type="radio" name="reaction" value={r} checked={form.reaction === r} onChange={() => set('reaction', r)} />
            {REACTION_LABEL[r]}
          </label>
        ))}
      </fieldset>
      <p className="hint">상한을 넘는 값은 상한으로 줄어요. 진행 중인 연습이 있으면 정리하고 새로 시작해요.</p>
      {error && <p role="alert" className="error">{error}</p>}
      <button type="submit" className="btn btn-primary" disabled={busy}>{busy ? '시작하는 중' : '연습 시작'}</button>
    </form>
  )
}
