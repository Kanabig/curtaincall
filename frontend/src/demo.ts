// 관리자 시연 화면의 표시 규칙. 서버 응답 값을 그대로 옮기고 계산하지 않는다.
import type { PracticeReaction, PracticeResult } from './api/types'

export const DEMO_NOTICE = '시연 봇은 브라우저 시뮬레이션이 아니라 실제 예매 API를 호출합니다.'

export const REACTIONS: PracticeReaction[] = ['SLOW', 'NORMAL', 'FAST']

export const REACTION_LABEL: Record<PracticeReaction, string> = {
  SLOW: '느림',
  NORMAL: '보통',
  FAST: '빠름',
}

/** 서버가 알려 준 상한 안으로 값을 맞춘다. 서버도 같은 값으로 줄인다 */
export function clamp(v: number, max: number): number {
  return Math.min(Math.max(Math.trunc(Number.isFinite(v) ? v : 1), 1), max)
}

/** 12345 → 12.3초, 61000 → 1분 1초 */
export function durationLabel(ms: number): string {
  if (ms < 60_000) return `${(ms / 1000).toFixed(1)}초`
  const s = Math.round(ms / 1000)
  return `${Math.floor(s / 60)}분 ${s % 60}초`
}

export const isRunning = (r: PracticeResult) => r.status === 'COUNTDOWN' || r.status === 'RUNNING'

/** 매진 여부 설명. 끝났는데 매진이 아니면 남은 좌석을 알려 준다 */
export function soldOutText(r: PracticeResult): string {
  if (r.soldOut) return r.soldOutAfterMs === null ? '매진' : `${durationLabel(r.soldOutAfterMs)} 만에 매진`
  if (isRunning(r)) return '아직 매진 전'
  const left = r.seatsTotal - r.seatsTakenByBots
  return `매진되지 않음 (봇이 끝난 뒤 ${left.toLocaleString('ko-KR')}석 남음)`
}

export interface ResultRow {
  label: string
  value: string
  tone?: 'danger'
}

export function resultRows(r: PracticeResult): ResultRow[] {
  const n = (v: number) => v.toLocaleString('ko-KR')
  return [
    { label: '점유 시도', value: `${n(r.holds.attempts)}회` },
    { label: '점유 성공', value: `${n(r.holds.succeeded)}회` },
    { label: '점유 충돌', value: `${n(r.holds.conflicts)}회` },
    { label: '봇이 잡은 좌석', value: `${n(r.seatsTakenByBots)} / ${n(r.seatsTotal)}석` },
    { label: '매진', value: soldOutText(r) },
    r.duplicateSeats === 0
      ? { label: '초과 판매', value: '0건' }
      : { label: '초과 판매', value: `${n(r.duplicateSeats)}건`, tone: 'danger' },
  ]
}
