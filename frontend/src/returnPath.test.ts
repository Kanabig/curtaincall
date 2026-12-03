import { describe, expect, it } from 'vitest'
import { returnPath } from './returnPath'

describe('returnPath', () => {
  it('보던 화면의 경로로 돌아간다', () => {
    expect(returnPath({ from: '/sessions/7/queue' })).toBe('/sessions/7/queue')
    expect(returnPath({ from: '/performances?keyword=a' })).toBe('/performances?keyword=a')
  })
  it('없거나 사이트 밖·로그인 화면이면 홈으로 간다', () => {
    expect(returnPath(null)).toBe('/')
    expect(returnPath({})).toBe('/')
    expect(returnPath({ from: 'https://evil.example' })).toBe('/')
    expect(returnPath({ from: '//evil.example' })).toBe('/')
    expect(returnPath({ from: '/login' })).toBe('/')
  })
})
