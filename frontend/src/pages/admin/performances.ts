import { api } from '../../api'
import type { PerformanceItem } from '../../api/types'

/** 등록한 공연 전체. 서버 한 페이지(100건)를 넘으면 이어서 읽는다. */
export async function allPerformances(): Promise<PerformanceItem[]> {
  const all: PerformanceItem[] = []
  for (let page = 0; ; page++) {
    const p = await api.admin.performances(page)
    all.push(...p.content)
    if (p.content.length === 0 || all.length >= p.totalElements) return all
  }
}
