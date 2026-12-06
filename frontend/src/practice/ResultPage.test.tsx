import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it } from 'vitest'
import ResultPage from './ResultPage'

const html = (path: string) =>
  renderToStaticMarkup(
    <MemoryRouter initialEntries={[path]}>
      <ResultPage />
    </MemoryRouter>,
  )

describe('결과 화면', () => {
  it('라운드를 모르면 결과 없음 안내와 다음 라운드 참가 링크를 보여 준다', () => {
    const out = html('/practice/result')
    expect(out).toContain('아직 볼 결과가 없어요')
    expect(out).toContain('/practice/lobby')
  })
  it('라운드가 있으면 결과를 불러오는 중으로 시작한다', () => {
    expect(html('/practice/result?round=3')).toContain('결과를 불러오는 중')
  })
})
