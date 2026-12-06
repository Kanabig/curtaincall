import { describe, expect, it } from 'vitest'
import { ApiError } from '../api/client'
import type { LobbyResponse } from '../api/types'
import { ROUND_RULES, adapt, formatSeconds, clockOffset, formatCountdown, isIdle, IDLE_STOP_MS, lobbyErrorKind, needsRejoin, remainingMs } from './lobby'

const base: LobbyResponse = {
  idle: false, roundId: 7, phase: 'WAITING', phaseEndsAt: null, saleOpenAt: '2026-12-06T03:00:30Z', participants: 3,
}

describe('adapt', () => {
  it('WAITING은 대기실, 오픈 이후 단계는 라운드로 이동', () => {
    expect(adapt(base).view.kind).toBe('ready')
    for (const phase of ['OPEN', 'SOLD_OUT', 'RELEASE'] as const) expect(adapt({ ...base, phase }).view.kind).toBe('inRound')
    for (const phase of ['RESULT', 'ENDED'] as const) expect(adapt({ ...base, phase }).view.kind).toBe('betweenRounds')
  })
  it('유휴 응답은 라운드 필드가 비어 있다', () => {
    const r = adapt({ idle: true, roundId: null, phase: null, phaseEndsAt: null, saleOpenAt: null, participants: 1 })
    expect(r.view.kind).toBe('idleServer')
    expect(r.saleOpenAt).toBeNull()
    expect(r.rules).toBe(ROUND_RULES)
  })
  it('오픈 시각을 epoch ms로 바꾼다', () => {
    expect(adapt(base).saleOpenAt).toBe(Date.parse('2026-12-06T03:00:30Z'))
  })
})

describe('서버 시각 카운트다운', () => {
  it('Date 헤더로 오프셋을 구하고 남은 시간에 반영한다', () => {
    const local = Date.parse('2026-12-06T03:00:00Z')
    const h = new Headers({ Date: 'Sun, 06 Dec 2026 03:00:10 GMT' })
    const off = clockOffset(h, local)
    expect(off).toBe(10_000)
    const open = Date.parse('2026-12-06T03:00:30Z')
    expect(remainingMs(open, local, off)).toBe(20_000)
  })
  it('헤더가 없으면 이전 오프셋을 유지하고 남은 시간은 0 밑으로 내려가지 않는다', () => {
    expect(clockOffset(new Headers(), 0, 1234)).toBe(1234)
    expect(remainingMs(1000, 5000, 0)).toBe(0)
  })
  it('mm:ss로 올림 표시한다', () => {
    expect(formatCountdown(42_000)).toBe('00:42')
    expect(formatCountdown(41_001)).toBe('00:42')
    expect(formatCountdown(0)).toBe('00:00')
    expect(formatCountdown(125_000)).toBe('02:05')
  })
})

describe('유휴 정지와 오류 구분', () => {
  it('마지막 조작 5분 뒤부터 유휴', () => {
    expect(isIdle(0, IDLE_STOP_MS - 1)).toBe(false)
    expect(isIdle(0, IDLE_STOP_MS)).toBe(true)
  })
  it('401은 입구로, 409는 재참가', () => {
    expect(lobbyErrorKind(new ApiError(401, {}))).toBe('unauthorized')
    expect(lobbyErrorKind(new Error('x'))).toBe('unavailable')
    expect(needsRejoin(new ApiError(409, { code: 'NOT_JOINED' }))).toBe(true)
    expect(needsRejoin(new ApiError(500, {}))).toBe(false)
  })
})

describe('규칙 표기', () => {
  it('초 단위 값을 초·분으로 표기한다', () => {
    expect(formatSeconds(20)).toBe('20초')
    expect(formatSeconds(180)).toBe('3분')
    expect(formatSeconds(90)).toBe('1분 30초')
  })
  it('규칙 상수는 라운드 시간 프로필과 같다', () => {
    expect(ROUND_RULES.holdSeconds).toBe(20)
    expect(ROUND_RULES.entrySeconds).toBe(180)
    expect(ROUND_RULES.minHoldRemainingSeconds).toBe(2)
  })
})
