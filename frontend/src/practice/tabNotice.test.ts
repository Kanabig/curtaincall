import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ADMITTED_TITLE, notifyAdmitted } from './tabNotice'

const listeners = new Set<() => void>()
const doc = {
  title: '원래 제목',
  hidden: false,
  addEventListener: (_: string, listener: () => void) => listeners.add(listener),
  removeEventListener: (_: string, listener: () => void) => listeners.delete(listener),
}

function show(visible: boolean) {
  doc.hidden = !visible
  for (const listener of [...listeners]) listener()
}

describe('notifyAdmitted', () => {
  beforeEach(() => vi.stubGlobal('document', doc))
  afterEach(() => {
    show(true)
    vi.unstubAllGlobals()
  })

  it('보이는 탭에서는 제목을 바꾸지 않는다', () => {
    notifyAdmitted()
    expect(doc.title).toBe('원래 제목')
    expect(listeners.size).toBe(0)
  })

  it('숨은 탭에서는 제목을 바꾸고 돌아오면 되돌린다', () => {
    show(false)
    notifyAdmitted()
    expect(doc.title).toBe(ADMITTED_TITLE)
    show(true)
    expect(doc.title).toBe('원래 제목')
    expect(listeners.size).toBe(0)
  })

  it('돌아오기 전에 또 알려도 원래 제목을 잃지 않는다', () => {
    show(false)
    notifyAdmitted()
    notifyAdmitted()
    show(true)
    expect(doc.title).toBe('원래 제목')
  })
})
