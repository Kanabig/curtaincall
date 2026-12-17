import type { RoundList, RoundScale } from '../api/types'
import { formatCountdown } from '../seatGrid'

export const ROUND_SCALES: readonly RoundScale[] = ['SMALL', 'MEDIUM', 'LARGE']
export const SCALE_NAMES: Record<RoundScale, string> = { SMALL: '소형', MEDIUM: '중형', LARGE: '대형' }

const KEY = 'practice.scale'
let cache: RoundScale | null = null

export function parseScale(raw: unknown): RoundScale {
  return ROUND_SCALES.find((s) => s === raw) ?? 'SMALL'
}

/** 참가할 라운드 크기. 탭 단위로 기억한다 */
export function saveScale(scale: RoundScale) {
  cache = scale
  try {
    sessionStorage.setItem(KEY, scale)
  } catch {
    // 저장소를 못 쓰면 이 탭의 메모리 값만 쓴다
  }
}

export function loadScale(): RoundScale {
  if (cache) return cache
  try {
    return parseScale(sessionStorage.getItem(KEY))
  } catch {
    return 'SMALL'
  }
}

export type RoundListItem = RoundList['rounds'][number]

/** 입구의 크기 설명. elapsedSec은 목록을 받은 뒤 지난 시간이다. 좌석 수를 아직 모르면(0) 뺀다 */
export function scaleSummary(item: RoundListItem, elapsedSec: number): string {
  const parts: string[] = []
  if (item.seats > 0) parts.push(`${item.seats.toLocaleString()}석`)
  if (item.phase === 'IDLE') parts.push('참가하면 시작돼요')
  else {
    parts.push(`봇 ${item.bots.toLocaleString()}명`)
    if (item.phase === 'WAITING') {
      const left = Math.max(0, (item.opensInSeconds ?? 0) - elapsedSec)
      parts.push(left > 0 ? `오픈까지 ${formatCountdown(left)}` : '곧 오픈')
    } else parts.push(item.phase === 'RUNNING' ? '진행 중' : '결과 발표')
  }
  return parts.join(' · ')
}
