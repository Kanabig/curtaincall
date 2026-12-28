import { describe, expect, it } from 'vitest'
import { ApiError } from '../api/client'
import type { LobbyResponse } from '../api/types'
import { DEFAULT_RULES, HEARTBEAT_MS, IDLE_STOP_MS, REJOIN_HEARTBEAT_MS, adapt, currentRules, formatCountdown, formatSeconds, heartbeatMs, isIdle, lobbyDelay, lobbyErrorKind, needsRejoin, rejoinCopy, remainingMs, roundTitle, saveRound, saveRules, serverOffset } from './lobby'

const base: LobbyResponse = {
  scale: 'SMALL',
  idle: false,
  roundId: 7,
  phase: 'WAITING',
  phaseEndsAt: null,
  saleOpenAt: '2026-12-06T03:00:30Z',
  sessionId: 11,
  participants: 3,
  bots: 47,
  serverTime: '2026-12-06T03:00:10Z',
  rules: { holdTtlSeconds: 20, entryTtlSeconds: 180, minHoldRemainingSeconds: 2, idleReclaimSeconds: 60, seats: 70, maxTickets: 4 },
}

describe('adapt', () => {
  it('WAITING은 대기실, 오픈 이후 단계는 라운드로 이동', () => {
    expect(adapt(base).view.kind).toBe('ready')
    for (const phase of ['OPEN', 'SOLD_OUT', 'RELEASE'] as const) expect(adapt({ ...base, phase }).view.kind).toBe('inRound')
    for (const phase of ['RESULT', 'ENDED'] as const) expect(adapt({ ...base, phase }).view.kind).toBe('betweenRounds')
  })
  it('대기열에서 돌아온 회차는 버튼으로 다시 들어가고, 다른 회차면 이동한다', () => {
    for (const phase of ['OPEN', 'SOLD_OUT', 'RELEASE'] as const) expect(adapt({ ...base, phase }, 0, '11').view).toEqual({ kind: 'rejoin', phase })
    expect(adapt({ ...base, phase: 'RESULT' }, 0, '11').view.kind).toBe('betweenRounds')
    expect(adapt({ ...base, phase: 'OPEN', sessionId: 12 }, 0, '11').view.kind).toBe('inRound')
    expect(adapt(base, 0, '11').view.kind).toBe('ready')
  })
  it('유휴 응답은 라운드 필드가 비어 있다', () => {
    const r = adapt({ ...base, idle: true, roundId: null, phase: null, saleOpenAt: null, sessionId: null, bots: 0 })
    expect(r.view.kind).toBe('idleServer')
    expect(r.saleOpenAt).toBeNull()
    expect(r.sessionId).toBeNull()
  })
  it('서버 필드를 화면 값으로 옮긴다', () => {
    const r = adapt(base, Date.parse('2026-12-06T03:00:00Z'))
    expect(r.sessionId).toBe(11)
    expect(r.bots).toBe(47)
    expect(r.rules).toEqual({ seats: 70, maxTickets: 4, holdSeconds: 20, entrySeconds: 180, minHoldRemainingSeconds: 2, idleReclaimSeconds: 60 })
    expect(r.clockOffset).toBe(10_000)
  })
  it('오픈 시각을 epoch ms로 바꾼다', () => {
    expect(adapt(base).saleOpenAt).toBe(Date.parse('2026-12-06T03:00:30Z'))
  })
})

describe('다시 들어가기', () => {
  it('매진 중에는 누를 수 없고, 진행·취소표 단계에서는 누를 수 있다', () => {
    expect(rejoinCopy('OPEN')).toMatchObject({ button: '이번 라운드에 다시 들어가기', canEnter: true })
    expect(rejoinCopy('SOLD_OUT')).toMatchObject({ button: '다음 라운드를 기다려요', canEnter: false })
    expect(rejoinCopy('RELEASE')).toMatchObject({ button: '취소표 잡으러 가기', canEnter: true })
  })
  it('매진·취소표 단계에서만 확인 간격을 줄인다', () => {
    expect(heartbeatMs({ kind: 'rejoin', phase: 'SOLD_OUT' })).toBe(REJOIN_HEARTBEAT_MS)
    expect(heartbeatMs({ kind: 'rejoin', phase: 'RELEASE' })).toBe(REJOIN_HEARTBEAT_MS)
    expect(heartbeatMs({ kind: 'rejoin', phase: 'OPEN' })).toBe(HEARTBEAT_MS)
    expect(heartbeatMs({ kind: 'betweenRounds' })).toBe(HEARTBEAT_MS)
    expect(heartbeatMs(undefined)).toBe(HEARTBEAT_MS)
  })
})

describe('서버 시각 카운트다운', () => {
  it('serverTime으로 오프셋을 구하고 남은 시간에 반영한다', () => {
    const local = Date.parse('2026-12-06T03:00:00Z')
    const off = serverOffset('2026-12-06T03:00:10Z', local)
    expect(off).toBe(10_000)
    const open = Date.parse('2026-12-06T03:00:30Z')
    expect(remainingMs(open, local, off)).toBe(20_000)
  })
  it('읽을 수 없는 시각은 오프셋 0이고 남은 시간은 0 밑으로 내려가지 않는다', () => {
    expect(serverOffset(undefined, 0)).toBe(0)
    expect(serverOffset('nope', 0)).toBe(0)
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
  it('저장한 서버 규칙을 다른 화면이 읽고, 없으면 기본값을 쓴다', () => {
    expect(currentRules()).toEqual(DEFAULT_RULES)
    saveRules({ ...DEFAULT_RULES, holdSeconds: 45 })
    expect(currentRules().holdSeconds).toBe(45)
    saveRules(DEFAULT_RULES)
  })
})

describe('roundTitle', () => {
  it('대기실에서 받은 회차면 크기와 번호를 붙인다', () => {
    saveRound({ sessionId: 9, roundId: 12, scale: 'SMALL' })
    expect(roundTitle('9')).toBe('소형 라운드 #12')
    expect(roundTitle(10)).toBe('연습 라운드')
  })
})

describe('lobbyDelay', () => {
  const ready = (saleOpenAt: number) => ({ view: { kind: 'ready' }, saleOpenAt, clockOffset: 0 }) as Parameters<typeof lobbyDelay>[0]

  it('오픈이 멀면 참가 확인 주기, 가까우면 오픈 시각에 맞춘다', () => {
    expect(lobbyDelay(ready(100_000), 0)).toBe(HEARTBEAT_MS)
    expect(lobbyDelay(ready(100_000), 97_000)).toBe(3000)
  })

  it('오픈 시각이 지났는데 전이 전이면 1초마다 확인한다', () => {
    expect(lobbyDelay(ready(100_000), 100_000)).toBe(1000)
  })

  it('첫 응답 전에는 참가 확인 주기다', () => {
    expect(lobbyDelay(null, 0)).toBe(HEARTBEAT_MS)
  })
})
