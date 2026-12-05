import { useEffect, useMemo, useState } from 'react'
import { Link, useParams } from 'react-router-dom'
import { api } from '../api'
import { useAuth } from '../auth'
import { ApiError, errorMessage } from '../api/client'
import type { PerformanceDetail, SessionItem, VenueInfo } from '../api/types'
import { CATEGORY_LABEL } from '../catalog'
import { Badge } from '../components/ui'
import { STATE_LABEL, won } from '../format'
import { cardOf, formatOpenCountdown, groupByDay, minPrice, slotLabel } from '../sessionCards'

type Tab = 'book' | 'info' | 'venue'

/** 이 폭부터 예매 패널이 오른쪽에 고정된다(booking.css와 같은 값) */
const WIDE = '(min-width: 1280px)'

function useWide() {
  const [wide, setWide] = useState(() => window.matchMedia?.(WIDE).matches ?? false)
  useEffect(() => {
    const mq = window.matchMedia?.(WIDE)
    if (!mq) return
    const on = () => setWide(mq.matches)
    mq.addEventListener('change', on)
    return () => mq.removeEventListener('change', on)
  }, [])
  return wide
}

/** 연습 기능이 켜져 있을 때만 true. 설정 호출이 실패하면(꺼짐·비로그인) 버튼을 숨긴다 */
function usePracticeEnabled(): boolean {
  const { user } = useAuth()
  const userId = user?.id
  const [on, setOn] = useState<number | null>(null)
  useEffect(() => {
    if (userId === undefined) return
    let stale = false
    api.practice
      .config()
      .then(() => !stale && setOn(userId))
      .catch(() => !stale && setOn(null))
    return () => {
      stale = true
    }
  }, [userId])
  return userId !== undefined && on === userId
}

export default function PerformanceDetailPage() {
  const { id = '' } = useParams()
  const practice = usePracticeEnabled()
  const [data, setData] = useState<PerformanceDetail | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [tab, setTab] = useState<Tab>('book')
  const wide = useWide()

  useEffect(() => {
    let stale = false
    api
      .performance(id)
      .then((d) => {
        if (stale) return
        setData(d)
        setError(null)
      })
      .catch((e) => !stale && setError(e instanceof ApiError && e.code === 'NOT_FOUND' ? '없는 공연입니다.' : errorMessage(e)))
    return () => {
      stale = true
    }
  }, [id])

  if (error) return <p role="alert" className="error">{error}</p>
  if (!data) return <p>불러오는 중</p>

  const price = minPrice(data.sessions)
  // 넓은 화면은 예매 패널이 따로 있어 예매 탭이 없다
  const current: Tab = wide && tab === 'book' ? 'info' : tab
  return (
    <div className="detail-layout">
      <article className="detail-main">
        <p><Link to="/performances">← 목록</Link></p>
        <div className="detail-head">
          {wide && (data.poster ? <img src={data.poster} alt="" /> : <div className="poster-empty" aria-hidden="true" />)}
          <div className="detail-summary">
            <span className="detail-genre">{data.genre ?? '공연'}</span>
            {data.categories.length > 0 && (
              <span className="badges">
                {data.categories.map((c) => <Badge key={c}>{CATEGORY_LABEL[c]}</Badge>)}
              </span>
            )}
            <h1>{data.name}</h1>
            {wide ? (
              <Facts data={data} price={price} />
            ) : (
              <p className="detail-meta">{[data.runtime, data.age, data.facilityName].filter(Boolean).join(' · ')}</p>
            )}
          </div>
        </div>

        <div role="tablist" aria-label="상세 정보" className="tabs">
          {!wide && <TabButton current={current} name="book" onPick={setTab}>예매</TabButton>}
          <TabButton current={current} name="info" onPick={setTab}>공연정보</TabButton>
          <TabButton current={current} name="venue" onPick={setTab}>공연장</TabButton>
        </div>
        {current === 'book' && (
          <div role="tabpanel" id="panel-book" aria-labelledby="tab-book" className="booking-panel">
            <Sessions sessions={data.sessions} practiceTo={practice ? `/performances/${data.id}/practice` : null} />
          </div>
        )}
        {current === 'info' && (
          <div role="tabpanel" id="panel-info" aria-labelledby="tab-info" className="intro">
            {!wide && <Facts data={data} price={price} />}
            {data.introImages.length === 0 ? (
              <p className="empty-box">등록된 소개 이미지가 없어요.</p>
            ) : (
              data.introImages.map((src, i) => <img key={src} src={src} loading="lazy" alt={`공연 소개 이미지 ${i + 1}`} />)
            )}
          </div>
        )}
        {current === 'venue' && (
          <div role="tabpanel" id="panel-venue" aria-labelledby="tab-venue">
            <VenuePanel name={data.facilityName} venue={data.venue} />
          </div>
        )}
      </article>

      {wide && (
        <aside aria-label="예매" className="booking-panel">
          <Sessions sessions={data.sessions} practiceTo={practice ? `/performances/${data.id}/practice` : null} />
        </aside>
      )}
    </div>
  )
}

function Facts({ data, price }: { data: PerformanceDetail; price: number | null }) {
  return (
    <dl>
      <dt>장소</dt><dd>{[data.facilityName, data.area && `(${data.area})`].filter(Boolean).join(' ') || '-'}</dd>
      <dt>기간</dt>
      <dd>
        {data.startDate} ~ {data.openRun ? '오픈런' : data.endDate} ({STATE_LABEL[data.state]})
        {data.dateGuidance && <> · {data.dateGuidance}</>}
      </dd>
      <dt>관람시간</dt><dd>{data.runtime || '-'}</dd>
      <dt>관람연령</dt><dd>{data.age || '-'}</dd>
      {data.cast && <><dt>출연</dt><dd>{data.cast}</dd></>}
      {data.producer && <><dt>제작사</dt><dd>{data.producer}</dd></>}
      <dt>가격</dt><dd><strong>{price !== null ? `${won(price)}부터` : (data.priceGuidance ?? '-')}</strong></dd>
    </dl>
  )
}

function TabButton({ current, name, onPick, children }: { current: Tab; name: Tab; onPick: (t: Tab) => void; children: string }) {
  return (
    <button
      type="button"
      role="tab"
      id={`tab-${name}`}
      aria-selected={current === name}
      aria-controls={`panel-${name}`}
      onClick={() => onPick(name)}
    >
      {children}
    </button>
  )
}

const yn = (v: boolean | null | undefined, yes: string, no: string) => (v === null || v === undefined ? null : v ? yes : no)

function safeUrl(url: string): string | null {
  const u = /^https?:\/\//i.test(url) ? url : `https://${url}`
  try {
    const parsed = new URL(u)
    return parsed.protocol === 'http:' || parsed.protocol === 'https:' ? parsed.href : null
  } catch {
    return null
  }
}

function VenuePanel({ name, venue }: { name: string | null; venue: VenueInfo | null }) {
  if (!venue) return <p className="empty-box">공연장 정보를 아직 받지 못했어요.</p>
  const a = venue.accessibility
  const access = a
    ? [yn(a.elevator, '엘리베이터 있음', '엘리베이터 없음'), yn(a.parking, '장애인 주차 있음', '장애인 주차 없음'), yn(a.restroom, '장애인 화장실 있음', '장애인 화장실 없음'), yn(a.ramp, '경사로 있음', '경사로 없음')]
        .filter(Boolean)
        .join(' · ')
    : ''
  const m = venue.amenities
  const amenities = m
    ? ([[m.cafe, '카페'], [m.restaurant, '식당'], [m.store, '편의점'], [m.playroom, '놀이방'], [m.nursingRoom, '수유실']] as const)
        .filter(([on]) => on)
        .map(([, label]) => label)
        .join(' · ')
    : ''
  const site = venue.website ? safeUrl(venue.website) : null
  return (
    <div className="card venue">
      {name && <strong>{name}</strong>}
      <dl>
        <dt>주차</dt><dd>{yn(venue.parkingLot, '가능', '불가') ?? '-'}</dd>
        <dt>장애인 시설</dt><dd>{access || '-'}</dd>
        <dt>편의시설</dt><dd>{amenities || '-'}</dd>
        <dt>전화</dt><dd>{venue.phone ? <a href={`tel:${venue.phone.replace(/[^\d+]/g, '')}`}>{venue.phone}</a> : '-'}</dd>
        <dt>홈페이지</dt><dd>{site ? <a href={site} target="_blank" rel="noopener noreferrer">{venue.website}</a> : '-'}</dd>
      </dl>
      <p className="hint">휠체어석이 있어도 공연장 장애인 시설이 없을 수 있어요. 방문 전 공연장에 확인해 주세요.</p>
    </div>
  )
}

function Sessions({ sessions, practiceTo }: { sessions: SessionItem[]; practiceTo: string | null }) {
  const days = useMemo(() => groupByDay(sessions), [sessions])
  const [picked, setPicked] = useState<string | null>(null)
  const [now, setNow] = useState(() => Date.now())
  const day = days.find((d) => d.key === picked) ?? days[0]
  const ticking = day?.sessions.some((s) => s.saleState === 'SCHEDULED') ?? false

  useEffect(() => {
    if (!ticking) return
    const t = setInterval(() => setNow(Date.now()), 1000)
    return () => clearInterval(t)
  }, [ticking])

  return (
    <>
      <h2>날짜와 회차</h2>
      {days.length === 0 && <p>예매할 수 있는 회차가 없습니다.</p>}
      {days.length > 0 && (
        <div role="group" aria-label="공연 날짜" className="day-chips">
          {days.map((d) => (
            <button key={d.key} type="button" aria-pressed={d === day} onClick={() => setPicked(d.key)}>{d.label}</button>
          ))}
        </div>
      )}
      <ul className="session-cards">
        {day?.sessions.map((s) => {
          const c = cardOf(s)
          const left = (Date.parse(s.saleOpenAt) - now) / 1000
          return (
            <li key={s.id} className={`session-card${c.action.kind === 'primary' ? ' on' : ''}`}>
              <div className="session-top">
                <strong>{slotLabel(s.startAt)}</strong>
                <span className={`state state-${c.tone}`}>{c.stateLabel}</span>
              </div>
              <div className="session-sub">
                <span>{s.prices.map((p) => `${p.grade} ${won(p.price)}`).join(' · ')}</span>
              </div>
              {c.note && <p className="session-note">{c.note}</p>}
              {c.countdown && (
                <p className="countdown" aria-label="오픈까지 남은 시간">
                  <span>오픈까지</span> <strong>{formatOpenCountdown(left)}</strong>
                </p>
              )}
              {c.action.enabled ? (
                <Link to={`/sessions/${s.id}/queue`} className={`btn ${c.action.kind === 'primary' ? 'btn-primary' : 'btn-outline'}`}>
                  {c.action.label}
                </Link>
              ) : (
                <button type="button" className="btn" disabled>{c.action.label}</button>
              )}
            </li>
          )
        })}
      </ul>
      <p className="hint">1인 회차당 4매 · 공연 전날 23:59까지 전액 환불</p>
      {practiceTo && (
        <div className="practice-entry">
          <Link to={practiceTo} className="btn btn-outline">연습하기</Link>
          <span className="hint">봇과 경쟁하며 실제 예매 흐름을 미리 겪어 볼 수 있어요.</span>
        </div>
      )}
    </>
  )
}
