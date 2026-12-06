import { useState, type FormEvent } from 'react'
import { useNavigate } from 'react-router-dom'
import { api } from '../api'
import { guestError, validateNickname } from './nickname'

export default function EntryPage() {
  const nav = useNavigate()
  const [nickname, setNickname] = useState('')
  const [fieldError, setFieldError] = useState<string | null>(null)
  const [formError, setFormError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)

  async function submit(e: FormEvent) {
    e.preventDefault()
    setFormError(null)
    const invalid = validateNickname(nickname)
    setFieldError(invalid)
    if (invalid) return
    setBusy(true)
    try {
      await api.guest(nickname)
      nav('/practice/lobby', { replace: true })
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
        {formError && <div role="alert" className="banner banner-danger">{formError}</div>}
        <button className="btn btn-primary" disabled={busy}>{busy ? '참가하는 중…' : '연습 참가하기'}</button>
      </form>
    </div>
  )
}
