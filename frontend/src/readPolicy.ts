import { ApiError } from './api/client'

// 조회의 응답 대기 상한. gateway 응답 타임아웃(5s)보다 길어 서버 지연은 504로 받고, 여기서는 멈춘 연결만 끊는다
export const READ_TIMEOUT_MS = 8000
// 좌석 배치는 응답이 커서 조금 더 기다린다
export const SEAT_MAP_TIMEOUT_MS = 10_000
/** 폴링이 연달아 이만큼 실패하면 화면이 낡았다고 알린다 */
export const STALE_AFTER_FAILURES = 3
export const STALE_NOTICE = '현황이 갱신되지 않고 있어요.'

/** 다시 보내면 성공할 수 있는 실패. 타임아웃·네트워크·429·5xx */
export const isTransient = (e: unknown) => !(e instanceof ApiError) || e.status === 429 || e.status >= 500

/** 일시 오류면 delays 간격으로 다시 시도한다 */
export async function withRetry<T>(load: () => Promise<T>, delays: readonly number[]): Promise<T> {
  for (let i = 0; ; i++) {
    try {
      return await load()
    } catch (e) {
      if (i >= delays.length || !isTransient(e)) throw e
      await new Promise((r) => setTimeout(r, delays[i]))
    }
  }
}
