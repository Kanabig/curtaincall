import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter, Route, Routes } from 'react-router-dom'
import { describe, expect, it } from 'vitest'
import PracticeApp from './PracticeApp'

const html = (path: string) =>
  renderToStaticMarkup(
    <MemoryRouter initialEntries={[path]}>
      <Routes>
        <Route path="/practice/*" element={<PracticeApp />} />
      </Routes>
    </MemoryRouter>,
  )

describe('연습 사이트 라우팅', () => {
  it('입구는 닉네임 입력과 참가 버튼을 보여 준다', () => {
    const out = html('/practice')
    expect(out).toContain('닉네임')
    expect(out).toContain('연습 참가하기')
  })
  it('대기실·라운드·결과 경로가 있다', () => {
    expect(html('/practice/lobby')).toContain('이번 라운드')
    expect(html('/practice/round')).toContain('라운드')
    expect(html('/practice/result')).toContain('결과')
  })
  it('좌석 선택 경로가 있다', () => {
    expect(html('/practice/sessions/1/seats')).toContain('좌석')
  })
})
