import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it } from 'vitest'
import QueueScreen, { type QueueViewState } from './QueueScreen'

const render = (view: QueueViewState, error: string | null = null) =>
  renderToStaticMarkup(
    <MemoryRouter>
      <QueueScreen view={view} error={error} initialAhead={100} now={0} onCancel={() => undefined} onReenter={() => undefined} />
    </MemoryRouter>,
  )

describe('연습 대기열 화면', () => {
  it('대기 중에는 순번·예상 입장·대기 취소를 보여 준다', () => {
    const out = render({ kind: 'queue', entry: { status: 'WAITING', position: 41, ahead: 40, etaSeconds: 30, pollAfterMs: 1000 } })
    expect(out).toContain('내 앞')
    expect(out).toContain('41번째')
    expect(out).toContain('30초 안에')
    expect(out).toContain('대기 취소')
  })
  it('매진 대기는 취소표 안내와 순서를 보여 준다', () => {
    const out = render({ kind: 'queue', entry: { status: 'SOLD_OUT', position: 7, ahead: 6, pollAfterMs: 1000 } })
    expect(out).toContain('취소표')
    expect(out).toContain('7번째')
  })
  it('입장 만료는 다시 들어가기와 대기실 링크를 보여 준다', () => {
    const out = render({ kind: 'expired' })
    expect(out).toContain('입장 시간이 지났어요')
    expect(out).toContain('대기열 다시 들어가기')
    expect(out).toContain('href="/practice/lobby"')
  })
  it('이탈·장애·종료 상태 문구에 예매처 표현이 없다', () => {
    for (const kind of ['dropped', 'unavailable', 'soldOut', 'suspended'] as const) {
      const out = render({ kind })
      expect(out).not.toContain('공연 정보')
      expect(out).not.toContain('다른 회차')
      expect(out).toContain('/practice/lobby')
    }
  })
  it('오류 메시지를 알린다', () => {
    expect(render({ kind: 'loading' }, '문제가 생겼어요')).toContain('문제가 생겼어요')
  })
})
