import type { QueueEntry, RoundList, RoundScale } from '../api/types'
import type { Exhaustion } from '../seatGrid'
import { formatSeconds } from './lobby'

/** 1인 한도를 넘겨 고르려 할 때 안내. max는 라운드 규칙의 최대 매수, booked는 이 회차에서 이미 확보한 좌석 수 */
export function limitMessage(max: number, booked: number, selected: number): string {
  if (booked <= 0) return `이 회차는 1인 ${max}매까지예요.`
  return `이 회차는 1인 ${max}매까지예요. 이미 확보한 ${booked}석과 고른 ${selected}석을 합쳐 ${max}매라 더 고를 수 없어요.`
}

/** 고르던 좌석을 다른 참가자가 먼저 잡았을 때 안내. 빠진 좌석 이름만 받는다 */
export function lostMessage(labels: string[]): string | null {
  if (labels.length === 0) return null
  return `${labels.join(', ')}을(를) 다른 참가자가 먼저 잡았어요. 그 좌석만 빠졌고 나머지는 그대로예요.`
}

export function exhaustionText(kind: Exhaustion): { title: string; desc: string } | null {
  if (kind === 'SOLD_OUT') return { title: '매진됐어요', desc: '취소표가 나오면 다시 고를 수 있어요. 이 화면에서 기다려 주세요.' }
  if (kind === 'NONE_LEFT') return { title: '남은 좌석이 없어요', desc: '점유된 좌석은 결제되지 않으면 시간이 지나 풀려요. 이 화면에서 기다리면 다시 고를 수 있어요.' }
  return null
}

export const EXPIRED_TITLE = '좌석 점유 시간이 지났어요'
export const EXPIRED_DESC = '정해진 시간 안에 결제하지 않아 좌석이 풀렸어요. 라운드가 끝나기 전에 다시 골라 주세요.'

/** 취소표로 입장했는데 고르던 좌석을 다른 참가자가 먼저 잡았을 때 안내 */
export function releaseMissedMessage(labels: string[]): string | null {
  if (labels.length === 0) return null
  return `취소표를 놓쳤어요. ${labels.join(', ')}을(를) 다른 참가자가 먼저 잡았어요. 남은 좌석은 다시 고를 수 있어요.`
}

/** 매진 전 자리 회수 조건 안내. 회수하지 않는 설정(0)이면 없다 */
export function idleNotice(idleSeconds: number): string | null {
  if (idleSeconds <= 0) return null
  return `좌석을 점유하지 않고 ${formatSeconds(idleSeconds)} 넘게 있으면 입장 자리가 회수돼요. 매진된 동안에는 회수하지 않아요.`
}

/** 내 대기열 상태를 봤을 때 입장 자리를 이미 잃었는지 */
export function reclaimed(entry: QueueEntry): boolean {
  return entry.status !== 'ADMITTED'
}

/** 입장 자리가 없을 때 안내. 예매를 확정하면 queue가 자리를 빼므로, 확정한 예매가 있으면 회수라고 하지 않는다 */
export function lostEntryText(booked: number): { title: string; desc: string } {
  if (booked > 0) return { title: '입장이 끝났어요', desc: '예매를 확정하면 입장 자리를 반납해요. 라운드가 끝나면 결과를 볼 수 있어요.' }
  return { title: '입장 자리가 회수됐어요', desc: '좌석을 점유하지 않은 시간이 길어 취소표는 고를 수 없어요. 라운드가 끝나면 결과를 볼 수 있어요.' }
}

/** 좌석 화면에 있는 동안 그 회차 크기의 라운드가 진행 구간을 벗어났으면 내 라운드는 끝난 것이다 */
export function roundOver(list: RoundList, scale: RoundScale): boolean {
  const round = list.rounds.find((r) => r.scale === scale)
  return round !== undefined && round.phase !== 'RUNNING'
}

export const ROUND_OVER_TITLE = '라운드가 끝났어요'
export const ROUND_OVER_DESC = '더 이상 좌석을 받지 않아요. 결과를 확인해 주세요.'
