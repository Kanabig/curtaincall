import { useEffect, useRef, useState, type FormEvent } from 'react'
import { Link, useLocation, useNavigate, useSearchParams } from 'react-router-dom'
import { api } from '../api'
import type { Page, PerformanceItem } from '../api/types'
import {
  CATEGORY_LABEL,
  GENRE_GROUPS,
  PRICES,
  REGIONS,
  SALE_STATES,
  SORTS,
  appliedConditions,
  assistParams,
  dateLabel,
  datePresets,
  genreLabel,
  periodLabel,
  pickGroup,
  priceLabel,
  readFilter,
  regionLabel,
  selectedGroup,
  toggled,
  toneOf,
  withParams,
  type Applied,
} from '../catalog'
import { ErrorPanel } from '../components/ResultPanel'
import { Badge, Button, Chip } from '../components/ui'
import { SALE_LABEL, SALE_TONE, won } from '../format'

const PAGE_SIZE = 20

interface Option {
  label: string
  pressed: boolean
  next: URLSearchParams
}

interface Facet {
  key: string
  value: string
  many: boolean
  options: Option[]
}

function facetsOf(params: URLSearchParams): Facet[] {
  const f = readFilter(params)
  const regions = f.region!
  const states = f.saleState!
  const summary = (labels: string[]) => (labels.length > 1 ? `${labels[0]} 외 ${labels.length - 1}` : (labels[0] ?? ''))
  return [
    {
      key: '지역',
      value: summary(regions.map(regionLabel)),
      many: true,
      options: REGIONS.map(([value, label]) => ({
        label,
        pressed: regions.includes(value),
        next: withParams(params, { region: toggled(regions, value) }),
      })),
    },
    {
      key: '날짜',
      value: dateLabel(f.from, f.to),
      many: false,
      options: [
        { label: '전체', pressed: !f.from && !f.to, next: withParams(params, { from: null, to: null }) },
        ...datePresets().map((d) => ({
          label: d.label,
          pressed: f.from === d.from && f.to === d.to,
          next: withParams(params, { from: d.from, to: d.to }),
        })),
      ],
    },
    {
      key: '가격',
      value: f.maxPrice ? priceLabel(Number(f.maxPrice)) : '',
      many: false,
      options: [
        { label: '전체', pressed: !f.maxPrice, next: withParams(params, { maxPrice: null }) },
        ...PRICES.map((n) => ({
          label: priceLabel(n),
          pressed: f.maxPrice === String(n),
          next: withParams(params, { maxPrice: String(n) }),
        })),
      ],
    },
    {
      key: '판매 상태',
      value: summary(states.map((s) => SALE_LABEL[s])),
      many: true,
      options: SALE_STATES.map((s) => ({
        label: SALE_LABEL[s],
        pressed: states.includes(s),
        next: withParams(params, { saleState: toggled(states, s) }),
      })),
    },
  ]
}

// [EVT-4, SRC-1] 공연 목록
export default function PerformanceListPage() {
  const [params, setParams] = useSearchParams()
  const location = useLocation()
  const query = params.toString()
  const [loaded, setLoaded] = useState<{ query: string; page?: Page<PerformanceItem>; error?: unknown } | null>(null)
  const [open, setOpen] = useState<string | null>(null)
  const [attempt, setAttempt] = useState(0)

  useEffect(() => {
    let stale = false
    api
      .performances(readFilter(new URLSearchParams(query)))
      .then((page) => !stale && setLoaded({ query, page }))
      .catch((e) => !stale && setLoaded({ query, error: e }))
    return () => {
      stale = true
    }
  }, [query, attempt])

  // 조건을 바꾼 직후에는 이전 결과를 남겨 두되 빈 결과 화면은 새 응답을 보고 정한다
  const result = loaded?.page
  const settled = loaded?.query === query
  const empty = settled && result != null && result.totalElements === 0
  const group = selectedGroup(params)
  const categories = params.getAll('category')
  const applied = appliedConditions(params)
  const facets = facetsOf(params)
  const facet = facets.find((f) => f.key === open)
  const sort = readFilter(params).sort ?? 'START'
  const sortLabel = SORTS.find(([v]) => v === sort)![1]
  // 말로 찾기를 조건으로 바꾸지 못했을 때의 안내. 조건을 바꾸면 이동 상태가 사라져 함께 닫힌다
  const fallback = (location.state as { fallback?: string } | null)?.fallback

  const apply = (next: URLSearchParams) => setParams(next)
  const clearAll = () => {
    setOpen(null)
    apply(withParams(new URLSearchParams(), { sort: params.get('sort') }))
  }
  const toggleOpen = (key: string) => setOpen(open === key ? null : key)

  function goto(page: number) {
    const next = new URLSearchParams(params)
    next.set('page', String(page))
    apply(next)
  }

  const lastPage = result ? Math.max(0, Math.ceil(result.totalElements / (result.size || PAGE_SIZE)) - 1) : 0

  return (
    <div className="catalog">
      <h1 className="list-title">공연 목록</h1>
      <SearchBar key={params.get('keyword') ?? ''} sort={params.get('sort')} keyword={params.get('keyword')} />
      {fallback && (
        <p role="status" className="notice">
          검색 조건으로 바꾸지 못해 <strong>'{fallback}'</strong>를 공연명으로 찾았어요. 장르나 지역 칩으로 좁혀 보세요.
        </p>
      )}

      <div role="group" aria-label="장르" className="chip-row">
        <Chip pressed={!group} onClick={() => apply(pickGroup(params, null))}>전체</Chip>
        {GENRE_GROUPS.map((g) => (
          <Chip key={g.key} pressed={group?.key === g.key} onClick={() => apply(pickGroup(params, g))}>
            {g.label}
          </Chip>
        ))}
      </div>

      {group && group.subs.length > 0 && (
        <div role="group" aria-label={`${group.label} 하위 분류`} className="sub-row">
          <button type="button" aria-pressed={categories.length === 0} onClick={() => apply(withParams(params, { category: null }))}>
            전체
          </button>
          {group.subs.map((c) => (
            <button
              key={c}
              type="button"
              aria-pressed={categories.includes(c)}
              onClick={() => apply(withParams(params, { category: toggled(categories, c) }))}
            >
              {CATEGORY_LABEL[c]}
            </button>
          ))}
        </div>
      )}

      <div role="group" aria-label="필터" className="chip-row">
        {facets.map((f) => (
          <button
            key={f.key}
            type="button"
            className={f.value ? 'facet facet-set' : 'facet'}
            aria-expanded={open === f.key}
            aria-label={f.value ? `${f.key}: ${f.value}` : f.key}
            onClick={() => toggleOpen(f.key)}
          >
            {f.value || f.key}
            <Chevron />
          </button>
        ))}
      </div>
      {facet && (
        <OptionPanel
          label={`${facet.key} 고르기`}
          hint={`${facet.key} · ${facet.many ? '여러 개 고를 수 있어요' : '하나만 고를 수 있어요'}`}
          options={facet.options}
          onPick={apply}
        />
      )}

      {!empty && applied.length > 0 && (
        <div role="group" aria-label="적용된 조건" className="applied">
          <AppliedChips applied={applied} onRemove={(a) => apply(a.remove(params))} />
          <button type="button" className="link-button" onClick={clearAll}>모두 지우기</button>
        </div>
      )}

      <div className="list-summary">
        <span aria-live="polite">{result ? `공연 ${result.totalElements}개` : ''}</span>
        <button type="button" className="sort-button" aria-expanded={open === '정렬'} aria-label={`정렬: ${sortLabel}`} onClick={() => toggleOpen('정렬')}>
          {sortLabel}
          <Chevron />
        </button>
      </div>
      {open === '정렬' && (
        <OptionPanel
          label="정렬 고르기"
          options={SORTS.map(([value, label]) => ({
            label,
            pressed: sort === value,
            next: withParams(params, { sort: value === 'START' ? null : value }),
          }))}
          onPick={(next) => {
            setOpen(null)
            apply(next)
          }}
        />
      )}

      {settled && loaded.error != null && <ErrorPanel error={loaded.error} onRetry={() => {
          setLoaded(null)
          setAttempt(attempt + 1)
        }} />}
      {!loaded && <p>불러오는 중</p>}

      {empty && (
        <section aria-live="polite" className="card empty">
          <strong>검색된 결과가 없어요.</strong>
          {applied.length > 0 && <span className="hint">조건을 하나씩 지워 보세요.</span>}
          {applied.length > 0 && (
            <div role="group" aria-label="적용된 조건" className="applied">
              <AppliedChips applied={applied} onRemove={(a) => apply(a.remove(params))} />
            </div>
          )}
          <div className="empty-actions">
            {applied.length > 0 && <Button type="button" onClick={clearAll}>조건 모두 지우기</Button>}
            <Link to="/" className="btn">곧 열리는 판매 보기</Link>
          </div>
        </section>
      )}

      {result && !empty && (
        <ul className="perf-list">
          {result.content.map((p) => (
            <li key={p.id}>
              <Link to={`/performances/${p.id}`}>
                <Poster item={p} />
                <span className="perf-text">
                  <span className="perf-genre">{genreLabel(p.genre)}</span>
                  <strong>{p.name}</strong>
                  <span className="perf-meta">
                    {[p.area && regionLabel(p.area), p.facilityName].filter(Boolean).join(' · ')} · {periodLabel(p)}
                  </span>
                  {p.minPrice != null && <span className="perf-meta">{won(p.minPrice)}부터</span>}
                  <span className="perf-tags">
                    {p.saleState && <Badge tone={SALE_TONE[p.saleState]}>{SALE_LABEL[p.saleState]}</Badge>}
                    {p.categories.filter((c) => c !== 'FESTIVAL').map((c) => (
                      <span key={c} className="tag">{CATEGORY_LABEL[c]}</span>
                    ))}
                  </span>
                </span>
              </Link>
            </li>
          ))}
        </ul>
      )}

      {result && lastPage > 0 && !empty && (
        <nav className="pager" aria-label="페이지">
          <button disabled={result.page <= 0} onClick={() => goto(result.page - 1)}>이전</button>
          <span>{result.page + 1} / {lastPage + 1}</span>
          <button disabled={result.page >= lastPage} onClick={() => goto(result.page + 1)}>다음</button>
        </nav>
      )}
    </div>
  )
}

function SearchBar({ sort, keyword }: { sort: string | null; keyword: string | null }) {
  const navigate = useNavigate()
  const location = useLocation()
  const focus = (location.state as { focusSearch?: boolean } | null)?.focusSearch
  // 응답을 기다리는 동안 화면을 벗어나거나 조건을 바꾸면 늦은 결과로 이동하지 않는다
  const generation = useRef(0)
  useEffect(
    () => () => {
      generation.current += 1
    },
    [location.key],
  )
  const [text, setText] = useState(keyword ?? '')
  const [busy, setBusy] = useState(false)

  async function submit(e: FormEvent) {
    e.preventDefault()
    const q = text.trim()
    if (!q || busy) return
    setBusy(true)
    const started = generation.current
    // search-assist가 응답하지 않아도 검색은 되어야 한다. 입력 전체를 공연명으로 찾는다
    let next = withParams(new URLSearchParams(), { keyword: q.slice(0, 100), sort })
    let fallback: string | undefined = q
    try {
      const result = await api.searchAssist(q)
      next = assistParams(result, sort)
      fallback = result.source === 'FALLBACK' ? (result.conditions.keyword ?? q) : undefined
    } catch {
      // 위에서 정한 공연명 검색을 쓴다
    }
    setBusy(false)
    if (generation.current !== started) return
    navigate(`/performances?${next}`, { state: fallback ? { fallback } : null })
  }

  return (
    <form role="search" className="search-bar" onSubmit={submit}>
      <SearchIcon />
      <input
        aria-label="말로 찾기"
        placeholder="내한 뮤지컬, 아이랑 볼 공연"
        maxLength={200}
        value={text}
        autoFocus={focus}
        onChange={(e) => setText(e.target.value)}
      />
      <Button variant="primary" disabled={busy}>찾기</Button>
    </form>
  )
}

function OptionPanel({ label, hint, options, onPick }: {
  label: string
  hint?: string
  options: Option[]
  onPick: (next: URLSearchParams) => void
}) {
  return (
    <div role="group" aria-label={label} className="option-panel">
      {hint && <span className="hint">{hint}</span>}
      <div className="option-list">
        {options.map((o) => (
          <button key={o.label} type="button" className="option" aria-pressed={o.pressed} onClick={() => onPick(o.next)}>
            {o.label}
          </button>
        ))}
      </div>
    </div>
  )
}

function AppliedChips({ applied, onRemove }: { applied: Applied[]; onRemove: (a: Applied) => void }) {
  return applied.map((a) => (
    <button key={a.name} type="button" className="applied-chip" aria-label={`${a.name} 조건 지우기`} onClick={() => onRemove(a)}>
      {a.name}
      <span aria-hidden="true">✕</span>
    </button>
  ))
}

function Poster({ item }: { item: PerformanceItem }) {
  return item.poster ? (
    <img className="poster" src={item.poster} alt="" loading="lazy" />
  ) : (
    <span className="poster" style={{ background: toneOf(item.genre) }} />
  )
}

const Chevron = () => (
  <svg aria-hidden="true" width="12" height="12" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.6" strokeLinecap="round">
    <path d="m6 9 6 6 6-6" />
  </svg>
)

const SearchIcon = () => (
  <svg aria-hidden="true" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2">
    <circle cx="11" cy="11" r="7" />
    <path d="m20 20-4-4" />
  </svg>
)
