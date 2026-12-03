import type { ReactNode } from 'react'
import { Link, useLocation } from 'react-router-dom'
import { ApiError } from '../api/client'

export type PanelTone = 'orange' | 'red' | 'gray' | 'green'

interface Action {
  label: string
  to?: string
  state?: unknown
  onClick?: () => void
}

interface Props {
  tone?: PanelTone
  mark: string
  title: string
  desc?: string
  info?: ReactNode
  primary?: Action
  secondary?: Action
  /** 상태가 바뀌면 보조기기에 알린다. 오류는 alert */
  role?: 'status' | 'alert'
}

function ActionButton({ action, primary }: { action: Action; primary: boolean }) {
  const cls = `btn ${primary ? 'btn-primary' : ''}`
  if (action.to) return <Link to={action.to} state={action.state} className={cls}>{action.label}</Link>
  return <button type="button" className={cls} onClick={action.onClick}>{action.label}</button>
}

/** 결제 결과, 로그인 필요, 오류처럼 한 가지 상태를 가운데에 보여 주는 화면 */
export function ResultPanel({ tone = 'orange', mark, title, desc, info, primary, secondary, role }: Props) {
  return (
    <section className="result" role={role} aria-labelledby="result-title">
      <div className={`result-mark result-${tone}`} aria-hidden="true">{mark}</div>
      <h1 id="result-title">{title}</h1>
      {desc && <p className="result-desc">{desc}</p>}
      {info && <div className="result-info">{info}</div>}
      <div className="result-actions">
        {primary && <ActionButton action={primary} primary />}
        {secondary && <ActionButton action={secondary} primary={false} />}
      </div>
    </section>
  )
}

/** 로그인 화면으로 보낸다. 로그인하면 지금 보던 주소로 돌아온다 */
export function LoginRequired({ expired = false }: { expired?: boolean }) {
  const loc = useLocation()
  const from = `${loc.pathname}${loc.search}`
  return expired ? (
    <ResultPanel mark="↺" title="다시 로그인해 주세요" desc="로그인한 지 오래되어 로그아웃되었어요." primary={{ label: '로그인', to: '/login', state: { from } }} />
  ) : (
    <ResultPanel
      mark="→"
      title="로그인이 필요해요"
      desc={'예매하려면 로그인해 주세요.\n로그인하면 보던 화면으로 돌아와요.'}
      primary={{ label: '로그인', to: '/login', state: { from } }}
      secondary={{ label: '홈으로', to: '/' }}
    />
  )
}

/** 불러오기에 실패했을 때 상태 코드별로 공통 오류 화면을 고른다 */
export function ErrorPanel({ error, onRetry }: { error: unknown; onRetry?: () => void }) {
  const status = error instanceof ApiError ? error.status : 0
  const retry = onRetry ? { label: '다시 시도', onClick: onRetry } : undefined
  if (status === 401) return <LoginRequired expired />
  if (status === 404) {
    return <ResultPanel tone="gray" mark="?" title="페이지를 찾을 수 없어요" desc="주소가 바뀌었거나 없는 페이지예요." primary={{ label: '홈으로', to: '/' }} />
  }
  if (status === 429) {
    return <ResultPanel role="alert" tone="red" mark="!" title="요청이 너무 많아요" desc={'짧은 시간에 요청이 몰렸어요.\n잠시 후 다시 시도해 주세요.'} primary={retry} secondary={{ label: '홈으로', to: '/' }} />
  }
  return <ResultPanel role="alert" tone="red" mark="!" title="잠시 문제가 생겼어요" desc="잠시 후 다시 시도해 주세요." primary={retry} secondary={{ label: '홈으로', to: '/' }} />
}
