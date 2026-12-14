import type { Exhaustion } from '../seatGrid'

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
