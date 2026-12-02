import type { SeatInfo } from './api/types'
import { MAX_SEATS, stateOf, type StatusSets } from './seatGrid'

export interface SectionInfo {
  key: string
  floor: number
  section: string
  total: number
  left: number
  seats: SeatInfo[]
}

export const sectionKey = (floor: number, section: string) => `${floor}:${section}`

/** 층·구역별 좌석과 남은 좌석 수(판매·점유 제외). 층, 구역 순으로 정렬한다. */
export function sectionsOf(seats: SeatInfo[], sets: StatusSets): SectionInfo[] {
  const map = new Map<string, SectionInfo>()
  for (const s of seats) {
    const key = sectionKey(s.floor, s.section)
    let info = map.get(key)
    if (!info) {
      info = { key, floor: s.floor, section: s.section, total: 0, left: 0, seats: [] }
      map.set(key, info)
    }
    info.seats.push(s)
    info.total++
    if (stateOf(sets, s.seatId) === 'FREE') info.left++
  }
  return [...map.values()].sort((a, b) => a.floor - b.floor || a.section.localeCompare(b.section, 'ko'))
}

/** 구역이 2개 이상일 때만 층·구역 배치도를 보여 준다. */
export const needsSectionPicker = (sections: SectionInfo[]) => sections.length >= 2

export function floorsOf(sections: SectionInfo[]): { floor: number; left: number; sections: SectionInfo[] }[] {
  const floors: { floor: number; left: number; sections: SectionInfo[] }[] = []
  for (const s of sections) {
    let f = floors.find((x) => x.floor === s.floor)
    if (!f) {
      f = { floor: s.floor, left: 0, sections: [] }
      floors.push(f)
    }
    f.left += s.left
    f.sections.push(s)
  }
  return floors
}

/** 좌표를 구역 안 기준으로 옮긴다. 원래 좌표의 최소값을 함께 돌려준다. */
export function rebase(seats: SeatInfo[]): { seats: SeatInfo[]; minX: number; minY: number } {
  let minX = Infinity
  let minY = Infinity
  for (const s of seats) {
    if (s.x < minX) minX = s.x
    if (s.y < minY) minY = s.y
  }
  if (!Number.isFinite(minX)) return { seats, minX: 0, minY: 0 }
  return { seats: seats.map((s) => ({ ...s, x: s.x - minX, y: s.y - minY })), minX, minY }
}

/** 남은 매수 = 한도 - 이미 예매한 좌석 - 지금 선택한 좌석 */
export const quotaLeft = (booked: number, selected: number) => Math.max(0, MAX_SEATS - booked - selected)

export const seatLabel = (s: SeatInfo) => `${s.floor}층 ${s.section}구역 ${s.row}열 ${s.number}번`

/** 같은 열의 연속 번호를 "3열 5·6번"처럼 묶는다. 여러 열이면 좌석별로 나열한다. */
export function summarize(seats: SeatInfo[]): string {
  if (seats.length === 0) return ''
  const rows = new Set(seats.map((s) => `${s.floor}-${s.section}-${s.row}`))
  if (rows.size === 1) {
    const [first] = seats
    return `${first.floor}층 ${first.section}구역 ${first.row}열 ${seats.map((s) => s.number).join('·')}번`
  }
  return seats.map(seatLabel).join(', ')
}
