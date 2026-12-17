import { useEffect, useState, type FormEvent } from 'react'
import { useNavigate } from 'react-router-dom'
import { api } from '../api'
import type { RoundList, RoundScale } from '../api/types'
import { guestError, validateNickname } from './nickname'
import ScalePicker from './ScalePicker'
import { loadScale, saveScale, scaleSummary } from './roundScale'

/** 라운드 목록을 읽는 주기. 요청 한도(IP당 초당 10회)를 같은 공유기의 여러 명이 나눠 써도 남는 값 */
const ROUNDS_POLL_MS = 5000
/** 계속 읽지 못하면 오래된 상태는 지운다 */
const ROUNDS_STALE_MS = 15_000

/** 크기별 현재 라운드. 읽지 못해도 참가에는 지장이 없다 */
function useRoundList() {
  const [data, setData] = useState<{ list: RoundList; at: number } | null>(null)
  const [now, setNow] = useState(() => Date.now())
  useEffect(() => {
    let stopped = false
    const load = async () => {
      if (document.hidden) return
      try {
        const list = await api.rounds.list()
        if (stopped) return
        setData({ list, at: Date.now() })
        setNow(Date.now())
      } catch {
        // 다음 주기에 다시 읽는다
      }
    }
    void load()
    const poll = setInterval(() => void load(), ROUNDS_POLL_MS)
    const clock = setInterval(() => setNow(Date.now()), 1000)
    return () => {
      stopped = true
      clearInterval(poll)
      clearInterval(clock)
    }
  }, [])

  return (scale: RoundScale) => {
    if (!data || now - data.at > ROUNDS_STALE_MS) return null
    const item = data.list.rounds.find((r) => r.scale === scale)
    return item ? scaleSummary(item, Math.max(0, Math.floor((now - data.at) / 1000))) : null
  }
}

export default function EntryPage() {
  const nav = useNavigate()
  const [nickname, setNickname] = useState('')
  const [fieldError, setFieldError] = useState<string | null>(null)
  const [formError, setFormError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const [scale, setScale] = useState(loadScale)
  const describe = useRoundList()

  function changeScale(next: RoundScale) {
    saveScale(next)
    setScale(next)
  }

  async function submit(e: FormEvent) {
    e.preventDefault()
    setFormError(null)
    const invalid = validateNickname(nickname)
    setFieldError(invalid)
    if (invalid) return
    setBusy(true)
    try {
      await api.guest(nickname)
      nav('/lobby', { replace: true })
    } catch (err) {
      const g = guestError(err)
      setFieldError(g.field ?? null)
      setFormError(g.form ?? null)
    } finally {
      setBusy(false)
    }
  }

  return (
    <div className="entry">
      <section className="entry-intro">
        <h1>오픈 시각에 맞춰<br />티켓팅을 연습해요</h1>
        <p>가입 없이 닉네임만 정하면 바로 참가해요. 대기열, 좌석 선택, 결제까지 실제와 같은 순서로 진행하고, 끝나면 내 기록을 보여 줘요.</p>
        <ul>
          <li>한 라운드는 대기 → 오픈 → 매진 → 취소표 → 결과 순으로 자동으로 돌아요.</li>
          <li>1인 4매까지 직접 고른 좌석만 예매할 수 있어요.</li>
          <li>결제는 연습용이라 실제 금액이 빠져나가지 않아요.</li>
        </ul>
      </section>
      <form className="card entry-form" onSubmit={(e) => void submit(e)} noValidate>
        <label className="field">닉네임
          <input
            value={nickname}
            onChange={(e) => setNickname(e.target.value)}
            autoComplete="nickname"
            maxLength={20}
            aria-invalid={!!fieldError}
            aria-describedby="nickname-hint"
          />
          <span id="nickname-hint" role={fieldError ? 'alert' : undefined} className={fieldError ? 'error field-hint' : 'field-hint'}>
            {fieldError ?? '2~20자. 라운드 결과 화면에 표시돼요.'}
          </span>
        </label>
        <ScalePicker value={scale} onChange={changeScale} describe={describe} />
        {formError && <div role="alert" className="banner banner-danger">{formError}</div>}
        <button className="btn btn-primary" disabled={busy}>{busy ? '참가하는 중…' : '연습 참가하기'}</button>
      </form>
    </div>
  )
}
