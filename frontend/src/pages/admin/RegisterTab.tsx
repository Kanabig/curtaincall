import { useEffect, useState, type FormEvent } from 'react'
import { Link } from 'react-router-dom'
import { api } from '../../api'
import { REASON_LABEL, blockedSummary, filterCandidates, type CandidateFilter } from '../../api/admin'
import type { Candidate, Page } from '../../api/types'
import { Badge, Button, Chip, EmptyState } from '../../components/ui'
import { STATE_LABEL } from '../../format'
import SyncPanel from './SyncPanel'
import { adminErrorMessage } from './errorMessage'

const SIZE = 50
const FILTERS: [CandidateFilter, string][] = [
  ['all', '전체'],
  ['registrable', '등록 가능만'],
  ['blocked', '판매 불가만'],
]

export default function RegisterTab() {
  const [input, setInput] = useState('')
  const [query, setQuery] = useState({ keyword: '', page: 0, version: 0 })
  const [data, setData] = useState<Page<Candidate> | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [filter, setFilter] = useState<CandidateFilter>('all')
  const [registering, setRegistering] = useState<string | null>(null)
  const [done, setDone] = useState<{ id: number; name: string } | null>(null)
  const [registerError, setRegisterError] = useState<string | null>(null)

  useEffect(() => {
    let stale = false
    api.admin.candidates(query.keyword, query.page, SIZE).then(
      (p) => {
        if (stale) return
        setData(p)
        setError(null)
      },
      (e) => {
        if (!stale) setError(adminErrorMessage(e))
      },
    )
    return () => {
      stale = true
    }
  }, [query])

  const reload = () => setQuery((q) => ({ ...q, version: q.version + 1 }))

  function search(e: FormEvent) {
    e.preventDefault()
    setQuery((q) => ({ keyword: input, page: 0, version: q.version + 1 }))
  }

  async function register(c: Candidate) {
    setRegistering(c.kopisId)
    setDone(null)
    setRegisterError(null)
    try {
      const r = await api.admin.registerPerformance(c.kopisId)
      setDone({ id: r.id, name: r.name })
      reload()
    } catch (e) {
      setRegisterError(`${c.name}: ${adminErrorMessage(e)}`)
    } finally {
      setRegistering(null)
    }
  }

  const rows = data ? filterCandidates(data.content, filter) : []
  const summary = data ? blockedSummary(data.content) : null
  const pages = data ? Math.max(1, Math.ceil(data.totalElements / SIZE)) : 1

  return (
    <>
      <SyncPanel onSynced={reload} />
      {done && (
        <div className="banner banner-success" role="status">
          <strong>'{done.name}'을(를) 판매 공연으로 등록했어요</strong>
          <span>회차를 추가하고 판매 오픈 시각을 정해야 판매가 열려요.</span>
          <Link to={`/admin/sessions?performance=${done.id}`}>회차 관리로</Link>
        </div>
      )}
      {registerError && <p role="alert" className="error">{registerError}</p>}

      <h2>판매할 공연 고르기</h2>
      <p className="hint">동기화된 공연에서 골라요. 여기서는 KOPIS를 호출하지 않아요.</p>
      <form className="filters" role="search" onSubmit={search}>
        <input aria-label="공연명 검색" placeholder="공연명으로 검색" value={input} maxLength={100} onChange={(e) => setInput(e.target.value)} />
        <Button>검색</Button>
        {FILTERS.map(([value, label]) => (
          <Chip key={value} pressed={filter === value} onClick={() => setFilter(value)}>{label}</Chip>
        ))}
      </form>

      {error && <p role="alert" className="error">{error}</p>}
      {!data && !error && <p>불러오는 중</p>}
      {data && (
        <>
          <p className="hint">
            검색 결과 {data.totalElements}건
            {summary && ` · 이 페이지에서 ${summary}`}
          </p>
          {rows.length === 0 ? (
            <EmptyState title="조건에 맞는 공연이 없어요">
              {filter !== 'all' && <p>필터는 지금 페이지의 공연에만 적용돼요.</p>}
            </EmptyState>
          ) : (
            <table className="admin-table">
              <thead>
                <tr>
                  <th>공연</th>
                  <th>공연장</th>
                  <th>기간</th>
                  <th>상태</th>
                  <th>등록</th>
                </tr>
              </thead>
              <tbody>
                {rows.map((c) => (
                  <tr key={c.kopisId}>
                    <td>
                      <strong>{c.name}</strong>
                      <div className="hint">{c.kopisId} · {c.genre ?? '장르 미상'} · {STATE_LABEL[c.state]}</div>
                    </td>
                    <td>{c.facilityName ?? '-'}</td>
                    <td>{c.startDate} ~ {c.endDate}</td>
                    <td>
                      {c.registered ? (
                        <Badge tone="warn">등록됨</Badge>
                      ) : c.registrable ? (
                        <Badge tone="success">등록 가능</Badge>
                      ) : (
                        <Badge>판매 불가</Badge>
                      )}
                    </td>
                    <td>
                      {c.registered ? (
                        <Link to={`/admin/sessions?performance=${c.performanceId}`}>회차 관리에서 회차 추가</Link>
                      ) : c.registrable ? (
                        <Button type="button" disabled={registering !== null} onClick={() => void register(c)}>판매 공연으로 등록</Button>
                      ) : (
                        <span>{c.reason ? REASON_LABEL[c.reason] : '-'}</span>
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
          {pages > 1 && (
            <div className="pager">
              <Button type="button" disabled={query.page === 0} onClick={() => setQuery((q) => ({ ...q, page: q.page - 1 }))}>이전</Button>
              <span>{query.page + 1} / {pages}</span>
              <Button type="button" disabled={query.page + 1 >= pages} onClick={() => setQuery((q) => ({ ...q, page: q.page + 1 }))}>다음</Button>
            </div>
          )}
        </>
      )}
    </>
  )
}
