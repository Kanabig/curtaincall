import { useEffect, useState } from 'react'
import { api } from './api'
import type { PerformanceDetail, SeatInfo, SessionDetail } from './api/types'

// 회차·공연·좌석 배치는 예매 화면 여러 곳이 같이 쓴다. 같은 요청은 한 번만 보내고, 실패한 요청은 캐시에서 뺀다.
const cache = new Map<string, Promise<unknown>>()

function once<T>(key: string, load: () => Promise<T>): Promise<T> {
  let p = cache.get(key) as Promise<T> | undefined
  if (!p) {
    p = load().catch((e) => {
      cache.delete(key)
      throw e
    })
    cache.set(key, p)
  }
  return p
}

export const loadSession = (id: number | string) => once<SessionDetail>(`session:${id}`, () => api.session(id))
export const loadPerformance = (id: number | string) => once<PerformanceDetail>(`perf:${id}`, () => api.performance(String(id)))
export const loadSeatMap = (sessionId: number | string) => once<SeatInfo[]>(`seats:${sessionId}`, () => api.seatMap(String(sessionId)))

export interface Show {
  session: SessionDetail
  performance: PerformanceDetail
}

export function loadShow(sessionId: number | string): Promise<Show> {
  return loadSession(sessionId).then(async (session) => ({ session, performance: await loadPerformance(session.performanceId) }))
}

/** 공연·회차 정보. 못 읽으면 null로 두고 화면은 번호만으로 보여 준다 */
export function useShow(sessionId: number | string | undefined): Show | null {
  const [show, setShow] = useState<{ id: string; value: Show } | null>(null)
  const id = sessionId === undefined ? '' : String(sessionId)
  useEffect(() => {
    if (!id) return
    let stale = false
    loadShow(id)
      .then((value) => !stale && setShow({ id, value }))
      .catch(() => undefined)
    return () => {
      stale = true
    }
  }, [id])
  return show?.id === id ? show.value : null
}

/** 회차의 좌석 배치에서 주어진 좌석만 고른다 */
export function useSeats(sessionId: number | string | undefined, seatIds: number[]): SeatInfo[] | null {
  const [map, setMap] = useState<{ id: string; value: Map<number, SeatInfo> } | null>(null)
  const id = sessionId === undefined ? '' : String(sessionId)
  useEffect(() => {
    if (!id) return
    let stale = false
    loadSeatMap(id)
      .then((list) => !stale && setMap({ id, value: new Map(list.map((s) => [s.seatId, s])) }))
      .catch(() => undefined)
    return () => {
      stale = true
    }
  }, [id])
  if (map?.id !== id) return null
  return seatIds.flatMap((sid) => map.value.get(sid) ?? [])
}
