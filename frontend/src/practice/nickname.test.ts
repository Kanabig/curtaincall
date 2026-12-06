import { describe, expect, it } from 'vitest'
import { ApiError } from '../api/client'
import { guestError, validateNickname } from './nickname'

describe('validateNickname', () => {
  it('허용 문자와 길이면 통과', () => {
    expect(validateNickname('티켓팅초보')).toBeNull()
    expect(validateNickname('ab')).toBeNull()
    expect(validateNickname('a b_c-d.e')).toBeNull()
    expect(validateNickname('  양끝공백  ')).toBeNull()
  })
  it('길이 범위를 벗어나면 거절', () => {
    expect(validateNickname('a')).not.toBeNull()
    expect(validateNickname(' a ')).not.toBeNull()
    expect(validateNickname('a'.repeat(21))).not.toBeNull()
    expect(validateNickname('a'.repeat(20))).toBeNull()
  })
  it('허용하지 않는 문자는 거절', () => {
    expect(validateNickname('a<b>')).not.toBeNull()
    expect(validateNickname('이름!')).not.toBeNull()
    expect(validateNickname('a​b')).not.toBeNull()
  })
})

describe('guestError', () => {
  it('429는 폼 오류로 안내', () => {
    expect(guestError(new ApiError(429, { code: 'TOO_MANY_REQUESTS' })).form).toMatch(/잠시 후/)
  })
  it('400은 닉네임 칸 오류', () => {
    expect(guestError(new ApiError(400, { code: 'INVALID_REQUEST' })).field).toBeDefined()
  })
  it('네트워크 오류는 연결 안내', () => {
    expect(guestError(new TypeError('fetch failed')).form).toMatch(/연결/)
  })
})
