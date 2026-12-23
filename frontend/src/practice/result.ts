import type { MyResult, ResultOutcome, RoundSummary } from '../api/types'

const KEY = 'practice.roundId'

/** 대기실에서 받은 라운드 ID. 결과 화면이 어느 라운드를 볼지 알기 위해 탭 단위로 기억한다 */
export function saveRoundId(id: number) {
  try {
    sessionStorage.setItem(KEY, String(id))
  } catch {
    // 저장소를 못 쓰면 결과 화면이 라운드를 찾지 못해 안내만 보인다
  }
}

export function loadRoundId(search = ''): number | null {
  const q = new URLSearchParams(search).get('round')
  let raw = q
  if (raw == null) {
    try {
      raw = sessionStorage.getItem(KEY)
    } catch {
      raw = null
    }
  }
  const n = Number(raw)
  return raw != null && Number.isInteger(n) && n > 0 ? n : null
}

export const OUTCOME_VIEW: Record<ResultOutcome, { mark: string; title: string; desc: string }> = {
  CONFIRMED: { mark: '예매 성공', title: '예매에 성공했어요', desc: '결제까지 마치고 좌석을 확정했어요.' },
  REFUNDED: { mark: '환불', title: '결제 중 좌석을 놓쳤어요', desc: '결제하는 사이 좌석을 잃어 환불 처리됐어요.' },
  CANCELLED: { mark: '취소', title: '확정 뒤 취소했어요', desc: '확정한 예매를 직접 취소했어요.' },
  MISSED: { mark: '실패', title: '이번에는 좌석을 잡지 못했어요', desc: '라운드가 끝날 때까지 확정한 예매가 없어요.' },
  IN_PROGRESS: { mark: '확인 중', title: '결제 결과를 확인하고 있어요', desc: '결제가 아직 끝나지 않았어요. 결과가 나오면 이 화면이 바뀌어요.' },
}

const gap = (from: string | null, to: string | null): number | null => {
  if (!from || !to) return null
  const ms = Date.parse(to) - Date.parse(from)
  return Number.isNaN(ms) ? null : Math.max(0, ms)
}

export interface Stage { label: string; ms: number | null }

/** 대기열(진입→입장), 좌석(입장→첫 점유), 결제. 거치지 않은 단계는 null이다 */
export function stages(r: MyResult): Stage[] {
  return [
    { label: '대기열', ms: gap(r.enteredAt, r.admittedAt) },
    { label: '좌석 선택', ms: gap(r.admittedAt, r.firstHoldAt) },
    { label: '결제', ms: r.paymentMillis },
  ]
}

/** 막대 너비(%). 가장 긴 단계를 100으로 두고, 값이 있으면 최소 4%는 보이게 한다 */
export function barWidths(list: Stage[]): number[] {
  const max = Math.max(0, ...list.map((s) => s.ms ?? 0))
  return list.map((s) => (s.ms == null || max === 0 ? 0 : Math.max(4, Math.round((s.ms / max) * 100))))
}

/** 먼저 확정한 순서 목록(top)에서의 내 순위. 목록에 없으면 null */
export function myRank(s: RoundSummary | null): number | null {
  const i = s?.top.findIndex((t) => t.me) ?? -1
  return i >= 0 ? i + 1 : null
}

export function formatMs(ms: number | null): string {
  if (ms == null) return '-'
  return ms < 1000 ? `${ms}ms` : `${(ms / 1000).toFixed(1)}초`
}

/** 결과 값에서 바로 계산하는 개선 제안. 서버는 제안 문구를 주지 않는다 */
export function suggestions(r: MyResult): string[] {
  const out: string[] = []
  if (r.queuePosition == null) {
    return ['대기열에 들어가지 못했어요. 오픈 시각 전에 대기실에서 기다리면 오픈과 동시에 대기열에 들어가요.']
  }
  if (r.admittedAt == null) out.push('입장 전에 라운드가 끝났어요. 오픈 직후 바로 대기열에 들어가 보세요.')
  if (r.holdConflicts > 0) {
    out.push(`다른 참가자가 먼저 잡은 좌석이 ${r.holdConflicts}번 있었어요. 인기 구역 말고 후보를 여러 곳 두면 덜 부딪혀요.`)
  }
  if (r.outcome === 'REFUNDED') out.push('시간 안에 결제를 시작해도 승인 전에 점유가 끝나면 좌석을 놓칠 수 있어요. 남은 시간이 넉넉할 때 결제해 보세요.')
  const seat = stages(r)[1].ms
  if (seat != null && r.outcome === 'CONFIRMED') out.push(`좌석 선택에 걸린 시간은 ${formatMs(seat)}이에요. 입장하자마자 원하는 구역을 정해 두면 줄일 수 있어요.`)
  if (r.firstHoldAt == null && r.admittedAt != null) out.push('입장했지만 좌석을 잡지 못했어요. 시도 횟수를 늘리고 빠르게 다음 좌석을 눌러 보세요.')
  if (out.length === 0 && r.outcome === 'CONFIRMED') out.push('특별히 놓친 단계가 없어요. 다음 라운드에서는 시간을 더 줄여 보세요.')
  return out
}

export const RESULT_POLL_MS = 5000
/** 서버는 라운드가 끝나고 20분까지 다시 모은다 */
const RESULT_POLL_LIMIT = (20 * 60_000) / RESULT_POLL_MS

export const shouldPollResult = (r: MyResult, polls: number) => r.outcome === 'IN_PROGRESS' && polls < RESULT_POLL_LIMIT

export type ResultKind = 'none' | 'joinedOnly' | 'played'

/** 참가만 한 경우는 대기열 진입 기록이 없다 */
export function resultKind(r: MyResult | null): ResultKind {
  if (!r) return 'none'
  return r.queuePosition == null && r.enteredAt == null ? 'joinedOnly' : 'played'
}
