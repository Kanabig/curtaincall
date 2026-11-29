import { describe, expect, it } from 'vitest'
import {
  GENRE_GROUPS,
  appliedConditions,
  assistParams,
  datePresets,
  openLabel,
  periodLabel,
  pickGroup,
  selectedGroup,
} from './catalog'

const group = (key: string) => GENRE_GROUPS.find((g) => g.key === key)!
const query = (s: string) => new URLSearchParams(s)

// [EVT-4, SRC-1]
describe('장르 묶음', () => {
  it('묶음을 고르면 KOPIS 장르를 모두 건다. 아동·가족은 하위 분류로 건다', () => {
    expect(pickGroup(query('category=DAEHAKRO&page=2'), group('dance')).toString()).toBe(
      new URLSearchParams([['genre', '무용(서양/한국무용)'], ['genre', '대중무용']]).toString(),
    )
    expect(pickGroup(query('genre=연극'), group('child')).toString()).toBe('category=CHILD')
  })

  it('묶음의 일부 장르만 걸려 있어도 그 묶음이 선택된다', () => {
    expect(selectedGroup(query('genre=대중무용'))?.key).toBe('dance')
    expect(selectedGroup(query('category=CHILD'))?.key).toBe('child')
    expect(selectedGroup(query(''))).toBeUndefined()
  })
})

describe('적용된 조건', () => {
  const p = query(
    'keyword=캣츠&genre=뮤지컬&category=VISIT&region=서울특별시&region=경기도&saleState=ON_SALE&maxPrice=50000&sort=END',
  )

  it('조건마다 하나씩 보여 주고 정렬은 빼고 센다', () => {
    expect(appliedConditions(p).map((a) => a.name)).toEqual([
      '공연명: 캣츠', '뮤지컬', '내한', '서울', '경기', '판매 중', '5만 원 이하',
    ])
  })

  it('하나를 지우면 나머지 조건과 정렬은 남는다', () => {
    const next = appliedConditions(p)[3].remove(p)
    expect(next.getAll('region')).toEqual(['경기도'])
    expect(next.get('sort')).toBe('END')
    expect(next.get('keyword')).toBe('캣츠')
  })

  it('장르를 지우면 하위 분류도 지운다', () => {
    const next = appliedConditions(p)[1].remove(p)
    expect(next.has('genre')).toBe(false)
    expect(next.has('category')).toBe(false)
  })
})

describe('날짜 선택지', () => {
  it.each([
    ['2026-11-25T12:00:00+09:00', '2026-11-28', '2026-11-29'], // 수
    ['2026-11-28T12:00:00+09:00', '2026-11-28', '2026-11-29'], // 토
    ['2026-11-29T00:30:00+09:00', '2026-11-29', '2026-11-29'], // 일, UTC로는 토요일
  ])('%s의 이번 주말', (now, from, to) => {
    expect(datePresets(new Date(now))[1]).toMatchObject({ from, to })
  })

  it('이번 달은 오늘부터 말일까지', () => {
    expect(datePresets(new Date('2026-11-25T12:00:00+09:00'))[2]).toMatchObject({ from: '2026-11-25', to: '2026-11-30' })
  })
})

describe('말로 찾기 결과', () => {
  it('말한 조건만 쿼리에 넣고 정렬은 유지한다', () => {
    const p = assistParams(
      {
        conditions: { region: '서울특별시', dateFrom: null, dateTo: null, genre: '뮤지컬', maxPrice: 50000, keyword: null },
        source: 'LLM',
      },
      'RECENT',
    )
    expect(Object.fromEntries(p)).toEqual({ region: '서울특별시', genre: '뮤지컬', maxPrice: '50000', sort: 'RECENT' })
  })

  it('하위 분류는 category로 채우고 그에 맞는 장르 칩이 선택된다', () => {
    const conditions = { region: null, dateFrom: null, dateTo: null, genre: null, maxPrice: null, keyword: null }
    const child = assistParams({ conditions: { ...conditions, categories: ['CHILD'] }, source: 'MOCK' }, null)
    expect(child.getAll('category')).toEqual(['CHILD'])
    expect(selectedGroup(child)?.key).toBe('child')
    const visit = assistParams({ conditions: { ...conditions, genre: '뮤지컬', categories: ['VISIT'] }, source: 'LLM' }, null)
    expect(selectedGroup(visit)?.key).toBe('musical')
    expect(visit.getAll('category')).toEqual(['VISIT'])
  })
})

describe('표기', () => {
  it('해가 바뀌는 기간은 끝 연도를 붙인다', () => {
    expect(periodLabel({ startDate: '2026-11-25', endDate: '2026-11-26' })).toBe('11.25~11.26')
    expect(periodLabel({ startDate: '2026-11-01', endDate: '2027-01-31' })).toBe('11.01~2027.01.31')
  })

  it('오픈 시각은 KST로 표시한다', () => {
    expect(openLabel('2026-11-24T01:00:00Z')).toBe('11.24(화) 10:00')
  })
})
