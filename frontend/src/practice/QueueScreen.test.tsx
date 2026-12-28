import { isValidElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it } from 'vitest'
import type { RoundClock } from './releaseView'
import QueueScreen, { type QueueViewState } from './QueueScreen'

const render = (view: QueueViewState, error: string | null = null, clock?: RoundClock) =>
  renderToStaticMarkup(
    <MemoryRouter>
      <QueueScreen view={view} error={error} initialAhead={100} now={0} clock={clock} onTakeSeat={() => undefined} onCancel={() => undefined} onReenter={() => undefined} />
    </MemoryRouter>,
  )

/** 렌더 전 element 트리에서 대기실 링크의 state를 모은다. 정적 마크업에는 state가 남지 않는다 */
function lobbyLinkStates(node: unknown): unknown[] {
  if (Array.isArray(node)) return node.flatMap(lobbyLinkStates)
  if (!isValidElement<Record<string, unknown>>(node)) return []
  if (node.props.to === '/lobby') return [node.props.state]
  return Object.values(node.props).flatMap(lobbyLinkStates)
}

describe('연습 대기열 화면', () => {
  it('대기 중에는 순번·예상 입장·대기 취소를 보여 준다', () => {
    const out = render({ kind: 'queue', entry: { status: 'WAITING', position: 41, ahead: 40, etaSeconds: 30, pollAfterMs: 1000 } })
    expect(out).toContain('내 앞')
    expect(out).toContain('41번째')
    expect(out).toContain('30초 안에')
    expect(out).toContain('대기 취소')
    expect(out).toContain('순번이 사라질 수 있어요')
  })
  it('매진 대기는 취소표 안내와 순서를 보여 준다', () => {
    const out = render({ kind: 'queue', entry: { status: 'SOLD_OUT', position: 7, ahead: 6, pollAfterMs: 1000 } })
    expect(out).toContain('취소표')
    expect(out).toContain('7번째')
    expect(out).toContain('순번이 사라질 수 있어요')
  })
  it('매진 대기 중에는 서버 기준 남은 시간을 보여 준다', () => {
    const out = render({ kind: 'queue', entry: { status: 'SOLD_OUT', position: 7, ahead: 6, pollAfterMs: 1000 } }, null, { phase: 'SOLD_OUT', endsAt: 90_000, offset: 0 })
    expect(out).toContain('취소표 구간까지 1:30')
    expect(out).not.toContain('결과 보기')
  })
  it('결과 구간이면 결과 링크가 뜬다', () => {
    const out = render({ kind: 'soldOut' }, null, { phase: 'RESULT', endsAt: null, offset: 0 })
    expect(out).toContain('href="/result"')
    expect(out).toContain('/lobby')
  })
  it('취소표 알림은 좌석 선택 버튼을 보여 준다', () => {
    const out = render({ kind: 'released' })
    expect(out).toContain('취소표가 나왔어요')
    expect(out).toContain('좌석 고르러 가기')
  })
  it('취소표를 기다리는 동안 남은 시간과 대기실 링크를 보여 준다', () => {
    const out = render({ kind: 'releaseWait' }, null, { phase: 'RELEASE', endsAt: 20_000, offset: 0 })
    expect(out).toContain('취소표를 기다리고 있어요')
    expect(out).toContain('취소표 구간 남은 시간 0:20')
    expect(out).toContain('href="/lobby"')
    expect(out).not.toContain('이미 매진')
  })
  it('취소표 구간이 끝나면 결과 링크 없이 대기실을 안내한다', () => {
    const out = render({ kind: 'releaseOver' }, null, { phase: 'RESULT', endsAt: null, offset: 0 })
    expect(out).toContain('취소표 구간이 끝났어요')
    expect(out).not.toContain('href="/result"')
    expect(out).toContain('href="/lobby"')
  })
  it('입장 만료는 다시 들어가기와 대기실 링크를 보여 준다', () => {
    const out = render({ kind: 'expired' })
    expect(out).toContain('입장 시간이 지났어요')
    expect(out).toContain('대기열 다시 들어가기')
    expect(out).toContain('href="/lobby"')
  })
  it('이탈·장애·종료 상태 문구에 예매처 표현이 없다', () => {
    for (const kind of ['dropped', 'unavailable', 'soldOut', 'suspended'] as const) {
      const out = render({ kind })
      expect(out).not.toContain('공연 정보')
      expect(out).not.toContain('다른 회차')
      expect(out).toContain('/lobby')
    }
  })
  it('오픈 전 화면을 빼고 대기실 링크가 회차를 넘긴다', () => {
    const states = (view: QueueViewState) =>
      lobbyLinkStates(QueueScreen({ view, error: null, initialAhead: 0, now: 0, sessionId: '7', onCancel: () => undefined, onReenter: () => undefined }))
    for (const kind of ['soldOut', 'releaseWait', 'releaseOver', 'suspended', 'expired', 'dropped', 'unavailable'] as const) expect(states({ kind })).toEqual([{ blockedSessionId: '7' }])
    // 넘기면 오픈 때 대기실이 대기열로 보내지 않는다
    expect(states({ kind: 'closed', opensAt: 0 })).toEqual([undefined])
  })
  it('오류 메시지를 알린다', () => {
    expect(render({ kind: 'loading' }, '문제가 생겼어요')).toContain('문제가 생겼어요')
  })
})
