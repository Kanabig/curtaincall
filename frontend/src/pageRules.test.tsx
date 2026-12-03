import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it } from 'vitest'
import { ApiError } from './api/client'
import type { UserInfo } from './api/types'
import { ErrorPanel } from './components/ResultPanel'
import { adminRedirect, afterHoldEnds } from './pageRules'
import { returnPath } from './returnPath'

const user = (role: UserInfo['role']): UserInfo => ({ id: 1, email: 'a@b.c', name: 'a', role })

describe('adminRedirect', () => {
  it('비로그인은 로그인으로 보내고 보던 주소를 남긴다', () => {
    const r = adminRedirect(null, { pathname: '/admin/sessions', search: '?page=2' })
    expect(r).toEqual({ to: '/login', state: { from: '/admin/sessions?page=2' } })
    expect(returnPath(r?.state)).toBe('/admin/sessions?page=2')
  })
  it('ADMIN이 아니면 홈으로 보낸다', () => {
    expect(adminRedirect(user('USER'), { pathname: '/admin', search: '' })).toEqual({ to: '/' })
  })
  it('ADMIN은 그대로 연다', () => {
    expect(adminRedirect(user('ADMIN'), { pathname: '/admin', search: '' })).toBeNull()
  })
})

describe('afterHoldEnds', () => {
  it('결제 전이면 만료 화면', () => {
    expect(afterHoldEnds('PENDING_PAYMENT', 'o-1')).toEqual({ expired: true })
  })
  it('다른 상태면 주문 화면으로 간다', () => {
    expect(afterHoldEnds('PAYMENT_REQUESTED', 'o-1')).toEqual({ to: '/orders/o-1' })
  })
})

describe('ErrorPanel', () => {
  const html = (error: unknown) =>
    renderToStaticMarkup(
      <MemoryRouter>
        <ErrorPanel error={error} onRetry={() => {}} />
      </MemoryRouter>,
    )
  it('목록 500 오류는 다시 시도 버튼을 보여 준다', () => {
    const out = html(new ApiError(500, { code: 'INTERNAL' } as never))
    expect(out).toContain('다시 시도')
    expect(out).toContain('role="alert"')
  })
})
