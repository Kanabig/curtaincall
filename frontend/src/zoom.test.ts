import { describe, expect, it } from 'vitest'
import { MAX_ZOOM, baseScale, centerOn, clampView, viewport, zoomAt } from './zoom'

const content = { w: 400, h: 300 }
const pane = { w: 200, h: 150 }

describe('zoom', () => {
  it('기본 배율은 폭에 맞추되 0.5~2배로 제한한다', () => {
    expect(baseScale(content, pane)).toBe(0.5)
    expect(baseScale({ w: 100, h: 100 }, { w: 390, h: 300 })).toBe(2)
    expect(baseScale({ w: 0, h: 0 }, pane)).toBe(1)
  })

  it('확대 배율은 1~4배로 제한한다', () => {
    expect(clampView({ z: 0.2, tx: 0, ty: 0 }, 0.5, content, pane).z).toBe(1)
    expect(clampView({ z: 9, tx: 0, ty: 0 }, 0.5, content, pane).z).toBe(MAX_ZOOM)
  })

  it('내용이 화면 밖으로 나가지 않고, 작으면 가운데에 둔다', () => {
    const big = clampView({ z: 2, tx: 500, ty: -9999 }, 0.5, content, pane)
    expect(big.tx).toBe(0)
    expect(big.ty).toBe(150 - 300)
    const small = clampView({ z: 1, tx: 50, ty: 50 }, 0.5, content, pane)
    expect([small.tx, small.ty]).toEqual([0, 0])
  })

  it('확대해도 누른 지점의 내용 위치가 그대로다', () => {
    const v = zoomAt({ z: 1, tx: 0, ty: 0 }, 0.5, 2, 100, 75, content, pane)
    expect(v.z).toBe(2)
    // 확대 전 (100,75)는 내용 좌표 (200,150). 확대 뒤에도 같은 화면 위치
    expect(200 * 0.5 * v.z + v.tx).toBeCloseTo(100)
    expect(150 * 0.5 * v.z + v.ty).toBeCloseTo(75)
  })

  it('미니맵 영역과 이동', () => {
    const v = { z: 2, tx: 0, ty: 0 }
    expect(viewport(v, 0.5, content, pane)).toEqual({ x: 0, y: 0, w: 0.5, h: 0.5 })
    const moved = centerOn(v, 0.5, 1, 1, content, pane)
    expect(viewport(moved, 0.5, content, pane)).toEqual({ x: 0.5, y: 0.5, w: 0.5, h: 0.5 })
  })
})
