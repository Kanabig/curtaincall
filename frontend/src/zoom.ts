export const MIN_ZOOM = 1
export const MAX_ZOOM = 4

export interface View {
  /** 배율(화면에 맞춘 기본 배율에 곱한다) */
  z: number
  tx: number
  ty: number
}

export interface Size {
  w: number
  h: number
}

/** 확대한 내용이 화면 밖으로 나가지 않게 이동량을 제한한다. 내용이 화면보다 작으면 가운데에 둔다. */
export function clampView(v: View, base: number, content: Size, pane: Size): View {
  const z = Math.min(MAX_ZOOM, Math.max(MIN_ZOOM, v.z))
  const scale = base * z
  const cw = content.w * scale
  const ch = content.h * scale
  const clamp = (t: number, c: number, p: number) => (c <= p ? (p - c) / 2 : Math.min(0, Math.max(p - c, t)))
  return { z, tx: clamp(v.tx, cw, pane.w), ty: clamp(v.ty, ch, pane.h) }
}

/** (px, py)(화면 좌표)가 가리키는 내용 위치를 그대로 두고 배율을 바꾼다. */
export function zoomAt(v: View, base: number, nextZ: number, px: number, py: number, content: Size, pane: Size): View {
  const z = Math.min(MAX_ZOOM, Math.max(MIN_ZOOM, nextZ))
  const from = base * v.z
  const to = base * z
  const cx = (px - v.tx) / from
  const cy = (py - v.ty) / from
  return clampView({ z, tx: px - cx * to, ty: py - cy * to }, base, content, pane)
}

/** 화면에 내용 전체가 들어오게 하는 기본 배율. 너무 작게 줄이지도, 크게 키우지도 않는다. */
export function baseScale(content: Size, pane: Size): number {
  if (content.w === 0 || pane.w === 0) return 1
  return Math.min(2, Math.max(0.5, pane.w / content.w))
}

/** 미니맵에서 지금 보이는 영역(0~1 비율) */
export function viewport(v: View, base: number, content: Size, pane: Size) {
  const scale = base * v.z
  const clamp01 = (n: number) => Math.min(1, Math.max(0, n))
  const x = clamp01(-v.tx / scale / content.w)
  const y = clamp01(-v.ty / scale / content.h)
  return {
    x,
    y,
    w: clamp01(pane.w / scale / content.w) || 1,
    h: clamp01(pane.h / scale / content.h) || 1,
  }
}

/** 미니맵의 (0~1) 위치가 화면 가운데에 오도록 옮긴다. */
export function centerOn(v: View, base: number, fx: number, fy: number, content: Size, pane: Size): View {
  const scale = base * v.z
  return clampView({ z: v.z, tx: pane.w / 2 - fx * content.w * scale, ty: pane.h / 2 - fy * content.h * scale }, base, content, pane)
}
