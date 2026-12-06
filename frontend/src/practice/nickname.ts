import { ApiError } from '../api/client'

// 서버 GuestRequest와 같은 규칙: 2~20자, 글자·숫자·공백·밑줄·하이픈·마침표, 앞뒤는 공백 불가
const NICKNAME = /^[\p{L}\p{N}_.-]([\p{L}\p{N} _.-]*[\p{L}\p{N}_.-])?$/u

export function validateNickname(raw: string): string | null {
  const v = raw.trim()
  const len = [...v].length
  if (len < 2 || len > 20) return '닉네임은 2~20자로 정해 주세요.'
  if (!NICKNAME.test(v)) return '글자, 숫자, 공백, _ - . 만 쓸 수 있어요.'
  return null
}

/** 게스트 발급 실패를 화면 문구로 바꾼다. 닉네임 칸 오류와 폼 전체 오류를 구분한다. */
export function guestError(e: unknown): { field?: string; form?: string } {
  if (e instanceof ApiError) {
    if (e.status === 429) return { form: '잠시 후 다시 시도해 주세요. 이 네트워크에서 참가 요청이 너무 많아요.' }
    if (e.status === 400) return { field: '사용할 수 없는 닉네임이에요. 2~20자, 글자·숫자·공백·_ - . 만 쓸 수 있어요.' }
    if (e.status >= 500) return { form: '서버에 문제가 있어요. 잠시 후 다시 시도해 주세요.' }
  }
  return { form: '연결할 수 없어요. 네트워크를 확인하고 다시 시도해 주세요.' }
}
