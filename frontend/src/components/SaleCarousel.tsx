import { useEffect, useRef, useState, type CSSProperties } from 'react'
import { Link } from 'react-router-dom'
import type { PerformanceItem } from '../api/types'
import { genreLabel, periodLabel, toneOf } from '../catalog'
import { SALE_LABEL, won } from '../format'

const INTERVAL_MS = 4500
const SWIPE_PX = 40

const reducedMotion = () => window.matchMedia?.('(prefers-reduced-motion: reduce)').matches ?? false

// 판매 중 배너. 손대거나 포커스가 들어오면 멈추고, 동작 줄이기 설정에서는 멈춘 채로 시작한다
export default function SaleCarousel({ items }: { items: PerformanceItem[] }) {
  const [index, setIndex] = useState(0)
  const [paused, setPaused] = useState(reducedMotion)
  const down = useRef<number | null>(null)
  const swiped = useRef(false)
  const count = items.length
  const current = Math.min(index, count - 1)
  const move = (step: number) => setIndex((current + step + count) % count)

  useEffect(() => {
    if (paused || count < 2) return
    const timer = setInterval(() => setIndex((i) => (i + 1) % count), INTERVAL_MS)
    return () => clearInterval(timer)
  }, [paused, count])

  return (
    <section aria-roledescription="carousel" aria-label="지금 예매 가능" className="carousel">
      <h2>지금 예매 가능</h2>
      <div className="carousel-stage">
        <div
          className="carousel-view"
          onFocus={() => setPaused(true)}
          onPointerDown={(e) => {
            setPaused(true)
            down.current = e.clientX
            swiped.current = false
          }}
          onPointerUp={(e) => {
            const dx = down.current == null ? 0 : e.clientX - down.current
            down.current = null
            if (Math.abs(dx) < SWIPE_PX) return
            swiped.current = true
            move(dx < 0 ? 1 : -1)
          }}
          onClickCapture={(e) => {
            if (swiped.current) e.preventDefault()
            swiped.current = false
          }}
        >
          <div className="carousel-track" style={{ '--index': current } as CSSProperties}>
            {items.map((p, i) => (
              <Link
                key={p.id}
                to={`/performances/${p.id}`}
                className="slide"
                style={{ background: toneOf(p.genre) }}
                aria-label={`${i + 1} / ${count}, ${p.name}`}
                inert={i !== current}
                draggable={false}
              >
                {p.poster && <img src={p.poster} alt="" draggable={false} />}
                <span className="slide-text">
                  <span className="slide-badge">{SALE_LABEL.ON_SALE}</span>
                  <span>{[genreLabel(p.genre), p.facilityName].filter(Boolean).join(' · ')}</span>
                  <strong>{p.name}</strong>
                  <span>{[periodLabel(p), p.minPrice != null ? won(p.minPrice) : null].filter(Boolean).join(' · ')}</span>
                </span>
              </Link>
            ))}
          </div>
          {count > 1 && (
            <>
              <button type="button" className="carousel-arrow prev" aria-label="이전 공연" onClick={() => move(-1)}>‹</button>
              <button type="button" className="carousel-arrow next" aria-label="다음 공연" onClick={() => move(1)}>›</button>
            </>
          )}
        </div>
        <div className="carousel-controls">
          {count > 1 && (
            <button type="button" aria-label={paused ? '자동 넘김 다시 시작' : '자동 넘김 일시정지'} onClick={() => setPaused(!paused)}>
              {paused ? '▶' : '❚❚'}
            </button>
          )}
          <Link to="/performances?saleState=ON_SALE" aria-label={`지금 예매 가능 ${count}개 중 ${current + 1}번째, 전체 보기`}>
            <strong>{current + 1}</strong> / {count} +
          </Link>
        </div>
      </div>
    </section>
  )
}
