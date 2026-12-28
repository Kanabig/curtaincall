import { ENTER_TIMEOUT_MS, QUEUE_TIMEOUT_MS } from '../queuePolling'
import { POST_TIMEOUT_MS } from '../postPolicy'
import { READ_TIMEOUT_MS, SEAT_MAP_TIMEOUT_MS } from '../readPolicy'
import { request, tokenStore } from './client'
import type {
  LobbyResponse,
  MyResult,
  RoundList,
  RoundScale,
  RoundSummary,
  Hold,
  MyHold,
  Order,
  OrderDetail,
  QueueEntry,
  ReservationPage,
  ReservationStatus,
  SeatInfo,
  SeatStatus,
  TokenResponse,
  UserInfo,
} from './types'

export const api = {



  enterQueue: (sessionId: string) =>
    request<QueueEntry>(`/queue/sessions/${sessionId}/entries`, { method: 'POST', auth: true, timeoutMs: ENTER_TIMEOUT_MS }),
  queueStatus: (sessionId: string) =>
    request<QueueEntry>(`/queue/sessions/${sessionId}/entries/me`, { auth: true, timeoutMs: QUEUE_TIMEOUT_MS }),
  leaveQueue: (sessionId: string) =>
    request<void>(`/queue/sessions/${sessionId}/entries/me`, { method: 'DELETE', auth: true }),

  // 배치는 회차가 판매되는 동안 바뀌지 않는다. ETag는 브라우저 HTTP 캐시가 처리한다
  seatMap: (sessionId: string) => request<SeatInfo[]>(`/sessions/${sessionId}/seat-map`, { timeoutMs: SEAT_MAP_TIMEOUT_MS }),
  seatStatus: (sessionId: string) => request<SeatStatus>(`/sessions/${sessionId}/seat-status`, { auth: true, timeoutMs: READ_TIMEOUT_MS }),
  hold: (sessionId: string, seatIds: number[], entryToken: string) =>
    request<Hold>(`/sessions/${sessionId}/holds`, {
      method: 'POST',
      body: { seatIds },
      auth: true,
      headers: { 'X-Entry-Token': entryToken },
      timeoutMs: POST_TIMEOUT_MS,
    }),
  myHolds: (sessionId: string) =>
    request<{ holds: MyHold[] }>(`/sessions/${sessionId}/holds`, { auth: true, timeoutMs: READ_TIMEOUT_MS }),
  releaseHold: (holdId: string) => request<void>(`/holds/${holdId}`, { method: 'DELETE', auth: true }),

  createOrder: (holdId: string, entryToken: string, idempotencyKey: string) =>
    request<Order>('/orders', {
      method: 'POST',
      body: { holdId },
      auth: true,
      headers: { 'X-Entry-Token': entryToken, 'Idempotency-Key': idempotencyKey },
      timeoutMs: POST_TIMEOUT_MS,
    }),
  startPayment: (orderId: string, cardToken: string, entryToken: string, idempotencyKey: string) =>
    request<{ status: string }>(`/orders/${orderId}/payment`, {
      method: 'POST',
      body: { method: 'CARD', cardToken },
      auth: true,
      headers: { 'X-Entry-Token': entryToken, 'Idempotency-Key': idempotencyKey },
      timeoutMs: POST_TIMEOUT_MS,
    }),
  order: (orderId: string) => request<OrderDetail>(`/orders/${orderId}`, { auth: true, timeoutMs: READ_TIMEOUT_MS }),
  reservations: (page: number, status?: ReservationStatus, size = 20) => {
    const p = new URLSearchParams({ page: String(page), size: String(size) })
    if (status) p.set('status', status)
    return request<ReservationPage>(`/reservations?${p}`, { auth: true, timeoutMs: READ_TIMEOUT_MS })
  },
  /** 게스트 발급(USR-5). 닉네임만 받아 토큰을 저장한다 */
  async guest(nickname: string) {
    const t = await request<TokenResponse>('/auth/guest', {
      method: 'POST',
      body: { nickname: nickname.trim() },
      timeoutMs: POST_TIMEOUT_MS,
    })
    tokenStore.set({ accessToken: t.accessToken, refreshToken: t.refreshToken })
  },
  rounds: {
    list: () => request<RoundList>('/rounds', { timeoutMs: READ_TIMEOUT_MS }),
    myResult: (roundId: number) => request<MyResult>(`/rounds/${roundId}/results/me`, { auth: true, timeoutMs: READ_TIMEOUT_MS }),
    summary: (roundId: number) => request<RoundSummary>(`/rounds/${roundId}/summary`, { auth: true, timeoutMs: READ_TIMEOUT_MS }),
  },
  lobby: {
    join: (scale: RoundScale) => request<LobbyResponse>(`/rounds/lobby/join?scale=${scale}`, { method: 'POST', auth: true, timeoutMs: READ_TIMEOUT_MS }),
    heartbeat: (scale: RoundScale) => request<LobbyResponse>(`/rounds/lobby/heartbeat?scale=${scale}`, { method: 'POST', auth: true, timeoutMs: READ_TIMEOUT_MS }),
  },
  async logout() {
    const t = tokenStore.get()
    tokenStore.set(null)
    if (t) {
      try {
        await request<void>('/auth/logout', { method: 'POST', body: { refreshToken: t.refreshToken } })
      } catch {
        // 서버 폐기에 실패해도 로컬 세션은 이미 지웠다
      }
    }
  },
  me: () => request<UserInfo>('/users/me', { auth: true, timeoutMs: READ_TIMEOUT_MS }),
}
