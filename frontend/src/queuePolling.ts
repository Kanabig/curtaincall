import { ApiError } from './api/client'

// 같은 요청을 다시 보내도 결과가 바뀌지 않는 코드. 이 코드에서만 폴링을 멈춘다.
const TERMINAL_CODES = new Set(['SESSION_NOT_FOUND', 'SESSION_NOT_ON_SALE', 'SESSION_SOLD_OUT', 'FORBIDDEN', 'BAD_REQUEST', 'INVALID_REQUEST'])

export const DEFAULT_RETRY_MS = 3000

// 순번 조회의 응답 대기 상한. 라운드의 admit-stale-after(10s)보다 짧아야 멈춘 요청 때문에 대기열에서 지워지지 않는다
export const QUEUE_TIMEOUT_MS = 2500
// 진입은 오픈 직후 몇 초씩 걸릴 수 있어 gateway의 queue 응답 타임아웃(15s)보다 길게 둔다. 먼저 끊으면 재시도가 부하만 더한다
export const ENTER_TIMEOUT_MS = 16_000
const AFTER_TIMEOUT_MS = 1000
const ENTER_RETRY_DELAYS_MS = [1000, 2000, 4000]
const ENTER_RETRY_STATUSES = new Set([429, 502, 503])

export function isTerminalQueueError(e: unknown): boolean {
  return e instanceof ApiError && TERMINAL_CODES.has(e.code)
}

/** 일시 오류 뒤 다음 시도까지의 간격. 서버가 알려 준 pollAfterMs를 우선한다. */
export function retryDelay(lastPollAfterMs?: number): number {
  return lastPollAfterMs && lastPollAfterMs > 0 ? lastPollAfterMs : DEFAULT_RETRY_MS
}

/** 순번 조회 실패 뒤의 간격. 타임아웃은 이미 기다린 만큼 짧게 다시 묻는다. */
export function pollRetryDelay(e: unknown, lastPollAfterMs?: number): number {
  const delay = retryDelay(lastPollAfterMs)
  return isTimeout(e) ? Math.min(delay, AFTER_TIMEOUT_MS) : delay
}

function isTimeout(e: unknown): boolean {
  return e instanceof DOMException && e.name === 'TimeoutError'
}

/**
 * 진입 실패를 자동으로 다시 시도할 때까지의 간격. 빨리 실패한 502·503·429·네트워크 오류만 다시 시도한다.
 * 타임아웃과 504는 이미 오래 기다린 것이라 바로 안내한다. 대상이 아니거나 횟수를 다 쓰면 null
 */
export function enterRetryDelay(e: unknown, retried: number): number | null {
  if (isTimeout(e) || (e instanceof ApiError && !ENTER_RETRY_STATUSES.has(e.status))) return null
  return ENTER_RETRY_DELAYS_MS[retried] ?? null
}
