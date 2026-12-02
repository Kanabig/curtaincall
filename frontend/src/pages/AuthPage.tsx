import { useState, type FormEvent } from 'react'
import { Link, Navigate, useLocation, useNavigate } from 'react-router-dom'
import { api } from '../api'
import { ApiError, errorMessage } from '../api/client'
import { useAuth } from '../auth'
import { Button } from '../components/ui'
import { returnPath } from '../returnPath'

type Tab = 'login' | 'signup'

export default function AuthPage({ initial }: { initial: Tab }) {
  const { user, login } = useAuth()
  const nav = useNavigate()
  const loc = useLocation()
  const [tab, setTab] = useState<Tab>(initial)
  const [form, setForm] = useState({ email: '', password: '', name: '' })
  const [formError, setFormError] = useState<string | null>(null)
  const [fieldError, setFieldError] = useState<{ email?: string; password?: string }>({})
  const [busy, setBusy] = useState(false)
  const signup = tab === 'signup'
  const set = (k: keyof typeof form) => (e: React.ChangeEvent<HTMLInputElement>) => setForm({ ...form, [k]: e.target.value })
  const back = returnPath(loc.state)

  function pick(next: Tab) {
    setTab(next)
    setFormError(null)
    setFieldError({})
  }

  async function submit(e: FormEvent) {
    e.preventDefault()
    setBusy(true)
    setFormError(null)
    setFieldError({})
    try {
      if (signup) await api.signUp(form)
      await login(form.email, form.password)
      nav(back, { replace: true })
    } catch (err) {
      if (err instanceof ApiError && err.code === 'EMAIL_DUPLICATED') setFieldError({ email: '이미 가입된 이메일이에요. 로그인해 주세요.' })
      else if (err instanceof ApiError && err.code === 'INVALID_CREDENTIALS') setFormError('이메일 또는 비밀번호가 맞지 않아요.')
      else if (signup && form.password.length < 8) setFieldError({ password: '비밀번호는 8자 이상이어야 해요.' })
      else setFormError(errorMessage(err))
    } finally {
      setBusy(false)
    }
  }

  // 이미 로그인한 상태로 들어오면 보던 화면으로 보낸다. 방금 로그인한 경우는 submit이 이동한다
  if (user && !busy) return <Navigate to={back} replace />

  return (
    <div className="auth">
      <section className="card auth-card">
        <header>
          <Link to="/" className="brand">curtain<span>call</span></Link>
          <span className="hint">{signup ? '이메일로 가입하고 바로 예매할 수 있어요.' : '예매하려면 로그인해 주세요.'}</span>
        </header>
        <div role="tablist" aria-label="로그인 또는 가입" className="tabs">
          <button role="tab" aria-selected={!signup} onClick={() => pick('login')}>로그인</button>
          <button role="tab" aria-selected={signup} onClick={() => pick('signup')}>가입</button>
        </div>
        <form className="auth-form" onSubmit={(e) => void submit(e)} noValidate={false}>
          {signup && (
            <label className="field">이름
              <input autoComplete="name" value={form.name} onChange={set('name')} maxLength={50} required />
            </label>
          )}
          <label className="field">이메일
            <input type="email" autoComplete="email" placeholder="name@example.com" value={form.email} onChange={set('email')} maxLength={254} required aria-invalid={!!fieldError.email} />
            {fieldError.email && <span role="alert" className="error field-hint">{fieldError.email}</span>}
          </label>
          <label className="field">비밀번호
            <input type="password" autoComplete={signup ? 'new-password' : 'current-password'} value={form.password} onChange={set('password')} minLength={signup ? 8 : undefined} maxLength={72} required aria-invalid={!!fieldError.password} />
            {fieldError.password && <span role="alert" className="error field-hint">{fieldError.password}</span>}
            {signup && !fieldError.password && <span className="field-hint">8~72자</span>}
          </label>
          {formError && <div role="alert" className="banner banner-danger">{formError}</div>}
          <Button variant="primary" disabled={busy}>{signup ? '가입하기' : '로그인'}</Button>
        </form>
        <p className="hint">로그인하면 보던 화면으로 돌아가요.</p>
      </section>
    </div>
  )
}
