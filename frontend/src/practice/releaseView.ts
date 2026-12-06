import type { RoundPhase } from '../api/types'
import { formatCountdown } from '../seatGrid'

/** 매진·취소표 화면이 쓰는 라운드 시계. 값은 모두 서버 응답과 서버 시각 보정에서 온다 */
export interface RoundClock {
  phase: RoundPhase | null
  /** 현재 구간이 끝나는 시각(epoch ms). 모르면 null */
  endsAt: number | null
  /** 서버 시각 - 로컬 시각(ms) */
  offset: number
}

export const NO_CLOCK: RoundClock = { phase: null, endsAt: null, offset: 0 }

export function phaseRemainingSec(c: RoundClock, localNow: number): number | null {
  if (c.endsAt === null) return null
  return Math.max(0, Math.ceil((c.endsAt - (localNow + c.offset)) / 1000))
}

/** 결과 화면으로 보낼 수 있는 구간인지 */
export function resultReady(phase: RoundPhase | null): boolean {
  return phase === 'RESULT' || phase === 'ENDED'
}

/** 남은 시간 줄. 구간 이름은 서버 구간(SOLD_OUT, RELEASE)에서 정한다 */
export function remainingLine(c: RoundClock, localNow: number): string | null {
  const sec = phaseRemainingSec(c, localNow)
  if (sec === null) return null
  if (c.phase === 'SOLD_OUT') return `취소표 구간까지 ${formatCountdown(sec)}`
  if (c.phase === 'RELEASE') return `취소표 구간 남은 시간 ${formatCountdown(sec)}`
  return null
}

export const RELEASED_TITLE = '취소표가 나왔어요'
export const RELEASED_DESC = '내 차례예요. 입장 시간 안에 좌석을 골라 점유해 주세요.\n다른 참가자도 같은 좌석을 노리고 있어요.'
export const RELEASE_MISSED_TITLE = '취소표를 먼저 잡혔어요'
export const RELEASE_MISSED_DESC = '고르는 사이 다른 참가자가 잡았어요. 남은 좌석이 있으면 다시 고를 수 있어요.\n새 취소표가 나오면 대기실에서 다시 알려요.'
