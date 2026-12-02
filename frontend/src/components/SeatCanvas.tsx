import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { CELL, seatAt, stateOf, type Layout, type StatusSets } from '../seatGrid'
import { baseScale, centerOn, clampView, viewport, zoomAt, type View } from '../zoom'

// 1만 석을 DOM으로 그리면 노드가 1만 개라 스크롤·상태 갱신이 느려져 canvas 한 장에 그린다.
const GRADE_COLORS = ['#fdba74', '#c4b5fd', '#86efac', '#fde047', '#f9a8d4']
export const GUTTER = 36
const MAX_BITMAP = 4096
const DOUBLE_TAP_MS = 300
const DRAG_PX = 6

interface Props {
  layout: Layout
  sets: StatusSets
  selected: ReadonlySet<number>
  mine: ReadonlySet<number>
  grades: string[]
  /** 열 이름 표시. 좌표 y → 열 */
  rowLabels: ReadonlyMap<number, string>
  /** 구역 안으로 옮기기 전의 좌표 최소값. 테스트가 좌석 위치를 계산하는 데 쓴다 */
  origin: { x: number; y: number }
  /** 확대 안내 문구 */
  hint: string
  onPick: (seatId: number) => void
}

export function gradeColor(grades: string[], grade: string): string {
  const i = grades.indexOf(grade)
  return GRADE_COLORS[(i < 0 ? 0 : i) % GRADE_COLORS.length]
}

export default function SeatCanvas({ layout, sets, selected, mine, grades, rowLabels, origin, hint, onPick }: Props) {
  const pane = useRef<HTMLDivElement>(null)
  const canvas = useRef<HTMLCanvasElement>(null)
  const [paneSize, setPaneSize] = useState({ w: 0, h: 0 })
  const [rawView, setView] = useState<View>({ z: 1, tx: 0, ty: 0 })

  const content = useMemo(() => ({ w: layout.width + GUTTER, h: layout.height }), [layout])
  const base = baseScale(content, paneSize)
  // 화면 크기가 바뀌면 범위 밖 이동량을 다시 맞춘다
  const view = useMemo(() => clampView(rawView, base, content, paneSize), [rawView, base, content, paneSize])
  const scale = base * view.z

  useLayoutEffect(() => {
    const el = pane.current
    if (!el) return
    const measure = () => setPaneSize({ w: el.clientWidth, h: el.clientHeight })
    measure()
    const ro = new ResizeObserver(measure)
    ro.observe(el)
    return () => ro.disconnect()
  }, [])

  const draw = useCallback(() => {
    const c = canvas.current
    const ctx = c?.getContext('2d')
    if (!c || !ctx) return
    const t0 = performance.now()
    const cssW = content.w * scale
    const cssH = content.h * scale
    const render = Math.min(scale * (window.devicePixelRatio || 1), MAX_BITMAP / Math.max(content.w, content.h))
    c.width = Math.max(1, Math.round(content.w * render))
    c.height = Math.max(1, Math.round(content.h * render))
    c.style.width = `${cssW}px`
    c.style.height = `${cssH}px`
    ctx.setTransform(render, 0, 0, render, 0, 0)
    ctx.clearRect(0, 0, content.w, content.h)
    ctx.fillStyle = '#57534e'
    ctx.font = '600 10px sans-serif'
    ctx.textBaseline = 'middle'
    for (const [y, label] of rowLabels) ctx.fillText(label, 2, y * CELL + CELL / 2, GUTTER - 6)
    const size = CELL - 2
    ctx.lineWidth = 1.5
    for (const s of layout.seats) {
      const state = stateOf(sets, s.seatId)
      const x = GUTTER + s.x * CELL + 1
      const y = s.y * CELL + 1
      const picked = selected.has(s.seatId)
      const isMine = mine.has(s.seatId)
      ctx.setLineDash([])
      if (isMine) ctx.fillStyle = '#15803d'
      else if (picked) ctx.fillStyle = '#c2410c'
      else if (state === 'SOLD') ctx.fillStyle = '#e7e5e4'
      else if (state === 'HELD') ctx.fillStyle = '#f5f5f4'
      else if (s.wheelchair) ctx.fillStyle = '#dbeafe'
      else ctx.fillStyle = gradeColor(grades, s.grade)
      ctx.fillRect(x, y, size, size)
      if (s.wheelchair && state === 'FREE' && !picked && !isMine) {
        ctx.strokeStyle = '#1d4ed8'
        ctx.strokeRect(x + 0.75, y + 0.75, size - 1.5, size - 1.5)
      } else if (state === 'HELD' && !picked && !isMine) {
        ctx.strokeStyle = '#a8a29e'
        ctx.setLineDash([2, 2])
        ctx.strokeRect(x + 0.75, y + 0.75, size - 1.5, size - 1.5)
      }
    }
    // 측정용: 개발자 도구에서 performance.getEntriesByName('seat-draw')로 확인한다
    performance.measure('seat-draw', { start: t0, end: performance.now() })
  }, [layout, sets, selected, mine, grades, rowLabels, content, scale])

  useEffect(() => {
    draw()
  }, [draw])

  // 제스처: 한 손가락 끌기=이동, 두 손가락=확대, 두 번 탭=확대 토글, 휠=확대
  const viewRef = useRef(view)
  const geo = useRef({ base, content, paneSize })
  const layoutRef = useRef(layout)
  const pickRef = useRef(onPick)
  useEffect(() => {
    viewRef.current = view
    geo.current = { base, content, paneSize }
    layoutRef.current = layout
    pickRef.current = onPick
  })

  useEffect(() => {
    const el = pane.current
    if (!el) return
    const pointers = new Map<number, { x: number; y: number }>()
    let start: { x: number; y: number; tx: number; ty: number } | null = null
    let moved = false
    let pinch: { dist: number; z: number } | null = null
    let lastTap = 0

    const local = (e: { clientX: number; clientY: number }) => {
      const r = el.getBoundingClientRect()
      return { x: e.clientX - r.left, y: e.clientY - r.top }
    }
    const apply = (fn: (v: View) => View) => setView((v) => fn(v))

    const onWheel = (e: WheelEvent) => {
      e.preventDefault()
      const p = local(e)
      const { base: b, content: c, paneSize: s } = geo.current
      apply((v) => zoomAt(v, b, v.z * (e.deltaY < 0 ? 1.15 : 1 / 1.15), p.x, p.y, c, s))
    }
    const onDown = (e: PointerEvent) => {
      pointers.set(e.pointerId, local(e))
      el.setPointerCapture(e.pointerId)
      if (pointers.size === 1) {
        const v = viewRef.current
        start = { ...local(e), tx: v.tx, ty: v.ty }
        moved = false
      } else if (pointers.size === 2) {
        const [a, b] = [...pointers.values()]
        pinch = { dist: Math.hypot(a.x - b.x, a.y - b.y), z: viewRef.current.z }
        moved = true
      }
    }
    const onMove = (e: PointerEvent) => {
      if (!pointers.has(e.pointerId)) return
      pointers.set(e.pointerId, local(e))
      const { base: b, content: c, paneSize: s } = geo.current
      if (pointers.size === 2 && pinch) {
        const [p1, p2] = [...pointers.values()]
        const dist = Math.hypot(p1.x - p2.x, p1.y - p2.y)
        const mx = (p1.x + p2.x) / 2
        const my = (p1.y + p2.y) / 2
        const z = pinch.z * (dist / pinch.dist)
        apply((v) => zoomAt(v, b, z, mx, my, c, s))
      } else if (pointers.size === 1 && start) {
        const p = pointers.get(e.pointerId)!
        const dx = p.x - start.x
        const dy = p.y - start.y
        if (!moved && Math.hypot(dx, dy) < DRAG_PX) return
        moved = true
        const st = start
        apply((v) => clampView({ z: v.z, tx: st.tx + dx, ty: st.ty + dy }, b, c, s))
      }
    }
    const onUp = (e: PointerEvent) => {
      const wasPinch = pointers.size >= 2
      const p = pointers.get(e.pointerId)
      pointers.delete(e.pointerId)
      if (pointers.size < 2) pinch = null
      if (wasPinch || !p || moved) {
        if (pointers.size === 0) start = null
        return
      }
      start = null
      // 탭
      const { base: b, content: c, paneSize: s } = geo.current
      const now = Date.now()
      if (now - lastTap < DOUBLE_TAP_MS && e.pointerType === 'touch') {
        lastTap = 0
        apply((v) => zoomAt(v, b, v.z > 1 ? 1 : 2.5, p.x, p.y, c, s))
        return
      }
      lastTap = now
      const v = viewRef.current
      const sc = b * v.z
      const cx = (p.x - v.tx) / sc - GUTTER
      const cy = (p.y - v.ty) / sc
      const seat = seatAt(layoutRef.current, cx, cy)
      if (seat) pickRef.current(seat.seatId)
    }
    const onCancel = (e: PointerEvent) => {
      pointers.delete(e.pointerId)
      if (pointers.size < 2) pinch = null
      if (pointers.size === 0) start = null
    }
    el.addEventListener('wheel', onWheel, { passive: false })
    el.addEventListener('pointerdown', onDown)
    el.addEventListener('pointermove', onMove)
    el.addEventListener('pointerup', onUp)
    el.addEventListener('pointercancel', onCancel)
    return () => {
      el.removeEventListener('wheel', onWheel)
      el.removeEventListener('pointerdown', onDown)
      el.removeEventListener('pointermove', onMove)
      el.removeEventListener('pointerup', onUp)
      el.removeEventListener('pointercancel', onCancel)
    }
  }, [])
  const zoomed = view.z > 1.01
  const vp = viewport(view, base, content, paneSize)
  const miniW = 112
  const miniH = Math.max(24, Math.min(84, (content.h / content.w) * miniW))
  const paneH = Math.min(content.h * base + 8, 520)

  return (
    <div className="seatpane-wrap">
      <div
        ref={pane}
        className="seatpane"
        style={{ height: Math.max(120, paneH) }}
        data-zoom={view.z.toFixed(2)}
      >
        <canvas
          ref={canvas}
          aria-label="좌석 배치도"
          data-content-w={content.w}
          data-gutter={GUTTER}
          data-origin-x={origin.x}
          data-origin-y={origin.y}
          style={{ transform: `translate(${view.tx}px, ${view.ty}px)` }}
        />
      </div>
      <p className="hint">{hint}</p>
      {zoomed && (
        <div className="minimap-bar">
          <button
            type="button"
            className="minimap"
            aria-label="구역 미니맵, 누르면 그 위치로 이동"
            style={{ width: miniW, height: miniH }}
            onClick={(e) => {
              const r = e.currentTarget.getBoundingClientRect()
              const fx = (e.clientX - r.left) / r.width
              const fy = (e.clientY - r.top) / r.height
              setView((v) => centerOn(v, base, fx, fy, content, paneSize))
            }}
          >
            <span
              className="minimap-view"
              style={{ left: `${vp.x * 100}%`, top: `${vp.y * 100}%`, width: `${vp.w * 100}%`, height: `${vp.h * 100}%` }}
            />
          </button>
          <button type="button" className="btn" onClick={() => setView({ z: 1, tx: 0, ty: 0 })}>전체 보기</button>
        </div>
      )}
    </div>
  )
}
