import type { Reservation, SeatInfo } from './api/types'
import { cancelDeadline } from './orderFlow'

const KST = 'Asia/Seoul'

function parts(iso: string | number | Date) {
  const f = new Intl.DateTimeFormat('ko-KR', {
    timeZone: KST,
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    weekday: 'short',
    hour: '2-digit',
    minute: '2-digit',
    hourCycle: 'h23',
  })
  return Object.fromEntries(f.formatToParts(new Date(iso)).map((p) => [p.type, p.value]))
}

/** 11.25(수) 20:00 */
export function shortWhen(iso: string | number | Date): string {
  const p = parts(iso)
  return `${p.month}.${p.day}(${p.weekday}) ${p.hour}:${p.minute}`
}

/** 2026.11.25(수) 20:00 */
export function fullWhen(iso: string | number | Date): string {
  return `${parts(iso).year}.${shortWhen(iso)}`
}

/** 11.18(수) */
export function shortDay(iso: string | number | Date): string {
  const p = parts(iso)
  return `${p.month}.${p.day}(${p.weekday})`
}

/** 11.24(화) 23:59 */
export const deadlineLabel = (startAtIso: string): string => shortWhen(cancelDeadline(startAtIso))

export const seatLabel = (s: SeatInfo): string => `${s.floor}층 ${s.section}구역 ${s.row}열 ${s.number}번`

/** 같은 열은 번호를 묶는다: 1층 B구역 3열 5·6번 */
export function seatSummary(seats: SeatInfo[]): string {
  const groups = new Map<string, SeatInfo[]>()
  for (const s of [...seats].sort((a, b) => a.floor - b.floor || a.section.localeCompare(b.section) || a.row.localeCompare(b.row, 'ko', { numeric: true }) || a.number - b.number)) {
    const k = `${s.floor}층 ${s.section}구역 ${s.row}열`
    groups.set(k, [...(groups.get(k) ?? []), s])
  }
  return [...groups].map(([k, list]) => `${k} ${list.map((s) => s.number).join('·')}번`).join(', ')
}

export type ReservationView = 'ACTIVE' | 'CANCELING' | 'CANCELLED' | 'WATCHED'

/** 목록·상세에 쓰는 표시 상태. 공연 시각이 지난 확정 예매는 관람 완료 */
export function reservationView(r: Pick<Reservation, 'status' | 'sessionStartAt'>, now = Date.now()): ReservationView {
  if (r.status === 'CANCELLED') return 'CANCELLED'
  if (r.status === 'CANCEL_REQUESTED') return 'CANCELING'
  return Date.parse(r.sessionStartAt) > now ? 'ACTIVE' : 'WATCHED'
}

export const VIEW_TEXT: Record<ReservationView, string> = {
  ACTIVE: '예매 완료',
  CANCELING: '취소 처리 중',
  CANCELLED: '취소·환불 완료',
  WATCHED: '관람 완료',
}

/** 다가오는 공연 탭: 예매가 살아 있는 것(취소 처리 중 포함). 나머지는 지난·취소 */
export const isUpcoming = (r: Pick<Reservation, 'status' | 'sessionStartAt'>, now = Date.now()): boolean => {
  const v = reservationView(r, now)
  return v === 'ACTIVE' || v === 'CANCELING'
}
