import type { AssistResult, Category, ListSaleState, PerformanceFilter, PerformanceItem, PerformanceSort } from './api/types'
import { SALE_LABEL, won } from './format'

// 화면의 장르 묶음. genres는 KOPIS 장르명 그대로다. 아동·가족은 장르가 아니라 하위 분류다
export interface GenreGroup {
  key: string
  label: string
  genres: string[]
  category?: Category
  subs: Category[]
  tone: string
}

export const GENRE_GROUPS: GenreGroup[] = [
  { key: 'musical', label: '뮤지컬', genres: ['뮤지컬'], subs: ['VISIT', 'LICENSE', 'CREATIVE', 'DAEHAKRO'], tone: '#fce7f3' },
  { key: 'play', label: '연극', genres: ['연극'], subs: ['DAEHAKRO'], tone: '#dcfce7' },
  { key: 'concert', label: '콘서트', genres: ['대중음악'], subs: ['VISIT'], tone: '#ffedd5' },
  { key: 'classic', label: '클래식·국악', genres: ['서양음악(클래식)', '한국음악(국악)'], subs: [], tone: '#e0e7ff' },
  { key: 'dance', label: '무용', genres: ['무용(서양/한국무용)', '대중무용'], subs: [], tone: '#fef3c7' },
  { key: 'child', label: '아동·가족', genres: [], category: 'CHILD', subs: [], tone: '#f3e8ff' },
  { key: 'etc', label: '복합·기타', genres: ['복합', '서커스/마술'], subs: [], tone: '#cffafe' },
]

export const CATEGORY_LABEL: Record<Category, string> = {
  CHILD: '아동',
  VISIT: '내한',
  LICENSE: '라이선스',
  CREATIVE: '창작',
  DAEHAKRO: '대학로',
  FESTIVAL: '축제',
}

export const REGIONS: [value: string, label: string][] = [
  ['서울특별시', '서울'],
  ['경기도', '경기'],
  ['인천광역시', '인천'],
  ['강원특별자치도', '강원'],
  ['부산광역시', '부산'],
  ['대구광역시', '대구'],
  ['대전광역시', '대전'],
  ['울산광역시', '울산'],
  ['세종특별자치시', '세종'],
  ['충청북도', '충북'],
  ['충청남도', '충남'],
  ['전북특별자치도', '전북'],
  ['전남광주통합특별시', '전남·광주'],
  ['경상북도', '경북'],
  ['경상남도', '경남'],
  ['제주특별자치도', '제주'],
]

export const regionLabel = (value: string) => REGIONS.find(([v]) => v === value)?.[1] ?? value

export const SALE_STATES: ListSaleState[] = ['ON_SALE', 'SCHEDULED']

export const PRICES = [30_000, 50_000, 100_000]

export const priceLabel = (n: number) => (n % 10_000 === 0 ? `${n / 10_000}만 원 이하` : `${won(n)} 이하`)

export const SORTS: [value: PerformanceSort, label: string][] = [
  ['START', '공연 임박순'],
  ['END', '종료 임박순'],
  ['RECENT', '최신 등록순'],
]

// URL 쿼리가 곧 목록 API 조건이다. 뒤로 가기·링크 공유가 그대로 동작한다
export function readFilter(p: URLSearchParams): PerformanceFilter {
  const sort = SORTS.find(([v]) => v === p.get('sort'))?.[0]
  return {
    keyword: p.get('keyword') ?? undefined,
    genre: p.getAll('genre'),
    category: p.getAll('category') as Category[],
    region: p.getAll('region'),
    from: p.get('from') ?? undefined,
    to: p.get('to') ?? undefined,
    maxPrice: p.get('maxPrice') ?? undefined,
    saleState: p.getAll('saleState') as ListSaleState[],
    sort,
    page: Number(p.get('page') ?? 0) || 0,
  }
}

/** 조건을 바꾼 새 쿼리. 값이 null이거나 빈 배열이면 지운다. 정렬·페이지 이동이 아닌 변경은 첫 페이지로 돌아간다 */
export function withParams(p: URLSearchParams, changes: Record<string, string | string[] | null>): URLSearchParams {
  const next = new URLSearchParams(p)
  next.delete('page')
  for (const [k, v] of Object.entries(changes)) {
    next.delete(k)
    for (const item of Array.isArray(v) ? v : [v]) if (item) next.append(k, item)
  }
  return next
}

export const toggled = (list: string[], value: string) =>
  list.includes(value) ? list.filter((v) => v !== value) : [...list, value]

export function selectedGroup(p: URLSearchParams): GenreGroup | undefined {
  const genres = p.getAll('genre')
  if (genres.length === 0) {
    return GENRE_GROUPS.find((g) => g.category && p.getAll('category').includes(g.category))
  }
  return GENRE_GROUPS.find((g) => genres.every((v) => g.genres.includes(v)))
}

/** 장르 칩을 고른 결과. 하위 분류는 장르에 딸린 것이라 함께 비운다 */
export const pickGroup = (p: URLSearchParams, g: GenreGroup | null) =>
  withParams(p, { genre: g?.genres ?? null, category: g?.category ?? null })

export const groupHref = (g: GenreGroup) => `/performances?${pickGroup(new URLSearchParams(), g)}`

export const genreLabel = (genre: string | null) =>
  GENRE_GROUPS.find((g) => genre != null && g.genres.includes(genre))?.label ?? genre ?? ''

const day = (d: Date) => d.toISOString().slice(0, 10)

/** 날짜 선택지. 오늘은 KST 기준이고 주말은 이번 주 토·일(일요일이면 그날)이다 */
export function datePresets(now = new Date()): { label: string; from: string; to: string }[] {
  const today = new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Seoul' }).format(now)
  const base = new Date(`${today}T00:00:00Z`)
  const plus = (n: number) => day(new Date(base.getTime() + n * 86_400_000))
  const weekday = base.getUTCDay()
  const saturday = weekday === 0 ? 0 : 6 - weekday
  const monthEnd = day(new Date(Date.UTC(base.getUTCFullYear(), base.getUTCMonth() + 1, 0)))
  return [
    { label: '오늘', from: today, to: today },
    { label: '이번 주말', from: plus(saturday), to: plus(weekday === 0 ? 0 : saturday + 1) },
    { label: '이번 달', from: today, to: monthEnd },
  ]
}

const shortDate = (iso: string) => iso.slice(5).replace('-', '.')

export function dateLabel(from?: string, to?: string, now = new Date()): string {
  if (!from && !to) return ''
  const preset = datePresets(now).find((d) => d.from === from && d.to === to)
  if (preset) return preset.label
  if (from === to) return shortDate(from!)
  return `${from ? shortDate(from) : ''}~${to ? shortDate(to) : ''}`
}

export interface Applied {
  name: string
  remove: (p: URLSearchParams) => URLSearchParams
}

/** 적용된 조건 줄. 정렬과 페이지는 조건이 아니다 */
export function appliedConditions(p: URLSearchParams, now = new Date()): Applied[] {
  const f = readFilter(p)
  const applied: Applied[] = []
  const add = (name: string, changes: Record<string, string | string[] | null>) =>
    applied.push({ name, remove: (cur) => withParams(cur, changes) })

  if (f.keyword) add(`공연명: ${f.keyword}`, { keyword: null })
  const group = selectedGroup(p)
  const genres = f.genre!
  const categories = f.category!
  if (genres.length > 0) {
    const whole = group && group.genres.length === genres.length
    // 장르를 지우면 그 장르의 하위 분류도 남길 이유가 없다
    add(whole ? group.label : genres.map(genreLabel).join(', '), { genre: null, category: null })
  }
  for (const c of categories) {
    const label = c === 'CHILD' && group?.category === 'CHILD' ? group.label : CATEGORY_LABEL[c]
    add(label ?? c, { category: categories.filter((x) => x !== c) })
  }
  for (const r of f.region!) add(regionLabel(r), { region: f.region!.filter((x) => x !== r) })
  for (const s of f.saleState!) add(SALE_LABEL[s] ?? s, { saleState: f.saleState!.filter((x) => x !== s) })
  if (f.from || f.to) add(dateLabel(f.from, f.to, now), { from: null, to: null })
  if (f.maxPrice) add(priceLabel(Number(f.maxPrice)), { maxPrice: null })
  return applied
}

/** 말로 찾기 결과를 목록 쿼리로 바꾼다. 말한 조건만 남기고 정렬은 유지한다 */
export function assistParams(result: AssistResult, sort: string | null): URLSearchParams {
  const c = result.conditions
  return withParams(new URLSearchParams(), {
    keyword: c.keyword,
    region: c.region,
    genre: c.genre,
    category: c.categories ?? null,
    from: c.dateFrom,
    to: c.dateTo,
    maxPrice: c.maxPrice == null ? null : String(c.maxPrice),
    sort,
  })
}

const dotted = (iso: string) => iso.replaceAll('-', '.')

export function periodLabel(p: Pick<PerformanceItem, 'startDate' | 'endDate'>): string {
  if (p.startDate === p.endDate) return shortDate(p.startDate)
  const sameYear = p.startDate.slice(0, 4) === p.endDate.slice(0, 4)
  return `${shortDate(p.startDate)}~${sameYear ? shortDate(p.endDate) : dotted(p.endDate)}`
}

export function openLabel(iso: string): string {
  const d = new Date(iso)
  const parts = new Intl.DateTimeFormat('ko-KR', {
    timeZone: 'Asia/Seoul', month: '2-digit', day: '2-digit', weekday: 'short', hour: '2-digit', minute: '2-digit', hourCycle: 'h23',
  }).formatToParts(d)
  const get = (type: Intl.DateTimeFormatPartTypes) => parts.find((x) => x.type === type)?.value ?? ''
  return `${get('month')}.${get('day')}(${get('weekday')}) ${get('hour')}:${get('minute')}`
}

export const toneOf = (genre: string | null) =>
  GENRE_GROUPS.find((g) => genre != null && g.genres.includes(genre))?.tone ?? '#f5f5f4'

export const upcomingFirst = (items: PerformanceItem[]) =>
  items
    .filter((p) => p.nextSaleOpenAt != null)
    .sort((a, b) => Date.parse(a.nextSaleOpenAt!) - Date.parse(b.nextSaleOpenAt!))
