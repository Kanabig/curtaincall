import { useEffect, useState } from 'react'
import { Link } from 'react-router-dom'
import { api } from '../api'
import { errorMessage } from '../api/client'
import type { PerformanceItem } from '../api/types'
import { GENRE_GROUPS, groupHref, openLabel, toneOf, upcomingFirst } from '../catalog'
import GenreIcon from '../components/GenreIcon'
import SaleCarousel from '../components/SaleCarousel'

const BANNERS = 5
const UPCOMING = 8

// [EVT-4] 홈
export default function HomePage() {
  const [onSale, setOnSale] = useState<PerformanceItem[]>([])
  const [upcoming, setUpcoming] = useState<PerformanceItem[] | null>(null)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    let stale = false
    const fail = (e: unknown) => !stale && setError(errorMessage(e))
    api
      .performances({ saleState: ['ON_SALE'] }, BANNERS)
      .then((r) => !stale && setOnSale(r.content))
      .catch(fail)
    // 목록 정렬에는 오픈 시각순이 없어 넉넉히 받아 화면에서 고른다
    api
      .performances({ saleState: ['SCHEDULED'] }, 100)
      .then((r) => !stale && setUpcoming(upcomingFirst(r.content).slice(0, UPCOMING)))
      .catch(fail)
    return () => {
      stale = true
    }
  }, [])

  return (
    <div className="catalog home">
      <h1 className="sr-only">홈</h1>
      <Link to="/performances" state={{ focusSearch: true }} className="search-entry">
        <span>이번 주말 서울에서 5만 원 이하 뮤지컬</span>
        <strong>말로 찾기</strong>
      </Link>

      <nav aria-label="장르 바로가기" className="genre-nav">
        {GENRE_GROUPS.map((g) => (
          <Link key={g.key} to={groupHref(g)}>
            <span style={{ background: g.tone }}><GenreIcon name={g.key} /></span>
            {g.label}
          </Link>
        ))}
        <Link to="/performances">
          <span><GenreIcon name="all" /></span>
          전체 보기
        </Link>
      </nav>

      {error && <p role="alert" className="error">{error}</p>}
      {onSale.length > 0 && <SaleCarousel items={onSale} />}

      <section className="upcoming" aria-labelledby="upcoming-title">
        <div className="section-head">
          <h2 id="upcoming-title">곧 열리는 판매</h2>
          <Link to="/performances?saleState=SCHEDULED">전체보기</Link>
        </div>
        {upcoming?.length === 0 && <p className="hint">예정된 판매가 없어요.</p>}
        <ul>
          {upcoming?.map((p) => (
            <li key={p.id}>
              <Link to={`/performances/${p.id}`}>
                {p.poster ? (
                  <img className="poster" src={p.poster} alt="" loading="lazy" />
                ) : (
                  <span className="poster" style={{ background: toneOf(p.genre) }} />
                )}
                <strong>{p.name}</strong>
                <span>{openLabel(p.nextSaleOpenAt!)} 오픈</span>
              </Link>
            </li>
          ))}
        </ul>
      </section>
    </div>
  )
}
