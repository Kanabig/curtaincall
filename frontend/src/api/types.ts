export type SaleState = 'SCHEDULED' | 'ON_SALE' | 'SUSPENDED' | 'CLOSED'

export interface PriceItem {
  grade: string
  price: number
}

export interface SessionItem {
  id: number
  startAt: string
  saleOpenAt: string
  saleState: SaleState
  prices: PriceItem[]
  admissionPerSecond: number
  maxActiveUsers: number
}

export interface TokenResponse {
  accessToken: string
  refreshToken: string
  expiresIn: number
}

export interface UserInfo {
  id: number
  email: string | null
  name: string
  role: 'USER' | 'ADMIN' | 'GUEST'
}

export type QueueEntry =
  | { status: 'WAITING'; position: number; ahead: number; etaSeconds: number; pollAfterMs: number }
  | { status: 'SOLD_OUT'; position: number; ahead: number; pollAfterMs: number }
  | { status: 'ADMITTED'; entryToken: string; expiresAt: string }
  | { status: 'EXPIRED' }

export interface SeatInfo {
  seatId: number
  floor: number
  section: string
  row: string
  number: number
  x: number
  y: number
  grade: string
  price: number
  wheelchair: boolean
}

export interface MyHold extends Hold {
  orderId: string | null
  /** 결제가 진행 중이면 만료 시각이 지나도 점유가 남는다 */
  paying: boolean
}

export interface SeatStatus {
  version: number
  held: number[]
  sold: number[]
}

export interface Hold {
  holdId: string
  seatIds: number[]
  expiresAt: string
}

export type OrderStatus =
  | 'PENDING_PAYMENT'
  | 'PAYMENT_REQUESTED'
  | 'CONFIRMED'
  | 'FAILED'
  | 'REFUNDING'
  | 'REFUNDED'
  | 'REFUND_FAILED'
  | 'EXPIRED'

export interface Order {
  orderId: string
  amount: number
  status: OrderStatus
  expiresAt: string
}

export interface OrderDetail {
  orderId: string
  sessionId: number
  seatIds: number[]
  amount: number
  status: OrderStatus
  paymentStatus: 'PROCESSING' | 'APPROVED' | 'FAILED' | 'REFUNDED' | null
  failureCode?: string | null
}

export type ReservationStatus = 'CONFIRMED' | 'CANCEL_REQUESTED' | 'CANCELLED'

export interface Reservation {
  reservationId: string
  sessionId: number
  sessionStartAt: string
  seatIds: number[]
  amount: number
  status: ReservationStatus
  createdAt: string
}

export interface ReservationPage {
  items: Reservation[]
  page: number
  size: number
  totalElements: number
  totalPages: number
}

export type RoundPhase = 'WAITING' | 'OPEN' | 'SOLD_OUT' | 'RELEASE' | 'RESULT' | 'ENDED'

export type RoundScale = 'SMALL' | 'MEDIUM' | 'LARGE'

/** POST /rounds/lobby/join, /heartbeat. idle이면 round 필드는 null이다 */
export interface LobbyResponse {
  scale: RoundScale
  idle: boolean
  roundId: number | null
  phase: RoundPhase | null
  phaseEndsAt: string | null
  saleOpenAt: string | null
  /** 라운드 회차. 아직 만들지 못했으면 null */
  sessionId: number | null
  participants: number
  bots: number
  /** 응답을 만든 서버 시각. 카운트다운 기준 시계를 맞추는 데 쓴다 */
  serverTime: string
  rules: {
    holdTtlSeconds: number
    entryTtlSeconds: number
    minHoldRemainingSeconds: number
    idleReclaimSeconds: number
    seats: number
    maxTickets: number
  }
}

export type ResultOutcome = 'CONFIRMED' | 'REFUNDED' | 'CANCELLED' | 'MISSED' | 'IN_PROGRESS'

/** GET /rounds/{id}/results/me. 시각은 서버 기록(ISO), 못 거친 단계는 null이다 */
export interface MyResult {
  roundId: number
  label: string
  outcome: ResultOutcome
  queuePosition: number | null
  enteredAt: string | null
  admittedAt: string | null
  firstAttemptAt: string | null
  firstHoldAt: string | null
  holdAttempts: number
  holdConflicts: number
  paymentMillis: number | null
  history: { orderId: string; status: string; at: string }[]
}

/** GET /rounds/{id}/summary */
export interface RoundSummary {
  roundId: number
  outcome: string
  saleOpenAt: string | null
  soldOutMillis: number | null
  userCount: number
  botCount: number
  results: { confirmed: number; refunded: number; cancelled: number; missed: number; inProgress: number }
  botReaction: { bots: number; min: number; median: number; p90: number; max: number } | null
  top: { label: string; bot: boolean; me: boolean; confirmedAfterMillis: number }[]
}

/** GET /rounds. 로그인 없이 부르는 규모별 현재 라운드. RUNNING은 오픈~취소표 구간이다 */
export interface RoundList {
  serverTime: string
  rounds: {
    scale: RoundScale
    phase: 'IDLE' | 'WAITING' | 'RUNNING' | 'ENDED'
    /** 대기 단계가 아니면 null */
    opensInSeconds: number | null
    participants: number
    bots: number
    /** 좌석 템플릿을 아직 못 읽었으면 0 */
    seats: number
  }[]
}
