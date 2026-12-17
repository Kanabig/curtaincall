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

/** 취소표를 기다리며 진입을 다시 시도하는 간격(0.8~1.2초). 같이 기다리는 사용자의 요청이 겹치지 않게 흩는다 */
export function releaseRetryMs(random = Math.random()): number {
  return 800 + Math.floor(random * 400)
}

/** 기다리던 회차의 취소표 구간이 끝났는지. 다음 라운드로 넘어가면 회차가 달라진다 */
export function releaseEnded(r: { sessionId: number | null; phase: RoundPhase | null }, sessionId: string): boolean {
  return String(r.sessionId) !== sessionId || r.phase !== 'RELEASE'
}

/** 취소표 버튼으로 들어와 대기열에 오르기 전에 회차가 닫혔는지. 참가 확인보다 진입 재시도가 먼저 알아도 같은 구간 종료 화면을 보여 준다 */
export function closedWhileWaiting(code: string, releaseWait: boolean, queued: boolean): boolean {
  return releaseWait && !queued && code === 'SESSION_NOT_ON_SALE'
}
