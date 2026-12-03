import { InputError } from '../../api/admin'
import { ApiError, errorMessage } from '../../api/client'

export function adminErrorMessage(e: unknown): string {
  if (e instanceof InputError) return e.message
  // 등급 불일치는 어떤 등급이 틀렸는지 서버 detail에 담겨 온다
  if (e instanceof ApiError && e.code === 'PRICE_GRADE_MISMATCH' && e.problem.detail) {
    return `${errorMessage(e)} (${e.problem.detail})`
  }
  return errorMessage(e)
}
