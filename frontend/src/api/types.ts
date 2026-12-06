export type PerformanceState = 'UPCOMING' | 'ONGOING' | 'ENDED'
export type SaleState = 'SCHEDULED' | 'ON_SALE' | 'SUSPENDED' | 'CLOSED'

export type Category = 'CHILD' | 'VISIT' | 'LICENSE' | 'CREATIVE' | 'DAEHAKRO' | 'FESTIVAL'
export type ListSaleState = Extract<SaleState, 'ON_SALE' | 'SCHEDULED'>
export type PerformanceSort = 'START' | 'END' | 'RECENT'

export interface PerformanceItem {
  id: number
  name: string
  genre: string | null
  area: string | null
  state: PerformanceState
  startDate: string
  endDate: string
  facilityName: string | null
  poster: string | null
  minPrice: number | null
  categories: Category[]
  saleState: ListSaleState | null
  /** 판매 예정 회차 중 가장 이른 오픈 시각 */
  nextSaleOpenAt: string | null
}

export interface Page<T> {
  content: T[]
  page: number
  size: number
  totalElements: number
}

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

export interface SessionDetail extends SessionItem {
  performanceId: number
}

export interface PerformanceDetail {
  id: number
  name: string
  genre: string | null
  area: string | null
  state: PerformanceState
  startDate: string
  endDate: string
  openRun: boolean
  facilityName: string | null
  poster: string | null
  runtime: string | null
  age: string | null
  priceGuidance: string | null
  dateGuidance: string | null
  /** 회차 등록 때 가격을 받아야 하는 등급. 안내문을 읽지 못한 공연은 빈 목록 */
  grades: string[]
  sessions: SessionItem[]
  cast: string | null
  producer: string | null
  introImages: string[]
  categories: Category[]
  venue: VenueInfo | null
}

/** 공연장 시설. 확인되지 않은 항목은 null */
export interface VenueInfo {
  phone: string | null
  website: string | null
  parkingLot: boolean | null
  accessibility: { elevator: boolean | null; parking: boolean | null; restroom: boolean | null; ramp: boolean | null } | null
  amenities: {
    cafe: boolean | null
    restaurant: boolean | null
    store: boolean | null
    playroom: boolean | null
    nursingRoom: boolean | null
  } | null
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

export interface PerformanceFilter {
  keyword?: string
  region?: string[]
  genre?: string[]
  from?: string
  to?: string
  state?: PerformanceState | ''
  maxPrice?: string
  saleState?: ListSaleState[]
  category?: Category[]
  sort?: PerformanceSort
  page?: number
}

export interface SessionBody {
  startAt: string
  saleOpenAt: string
  prices: PriceItem[]
  admissionPerSecond: number
  maxActiveUsers: number
}

export interface AdminSession extends SessionBody {
  sessionId: number
  performanceId: number
  venueId: string
}

export type CandidateReason = 'PERFORMANCE_NOT_SYNCED' | 'HALL_UNKNOWN' | 'HALL_NO_SEAT_SCALE' | 'HALL_SEAT_SCALE_TOO_LARGE'

export interface Candidate {
  kopisId: string
  name: string
  facilityName: string | null
  genre: string | null
  state: PerformanceState
  startDate: string
  endDate: string
  registered: boolean
  performanceId: number | null
  registrable: boolean
  reason: CandidateReason | null
}

export interface KopisRun {
  id: number
  status: 'RUNNING' | 'SUCCESS' | 'PARTIAL' | 'FAILED' | 'SKIPPED'
  /** calls·listed·detailsFetched는 실행이 끝날 때 기록된다 */
  calls: number
  listed: number
  detailsFetched: number
  error: string | null
}

export interface KopisSyncStatus {
  /** false면 fixture 모드라 호출 수를 세지 않는다 */
  metered: boolean
  dailyLimit: number
  remaining: number
  syncMaxCalls: number
  lastRun: KopisRun | null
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

export interface ReservationDetail extends Omit<Reservation, 'seatIds'> {
  orderId: string
  seats: { seatId: number; grade: string; price: number }[]
}

export interface ReservationPage {
  items: Reservation[]
  page: number
  size: number
  totalElements: number
  totalPages: number
}

export type RoundPhase = 'WAITING' | 'OPEN' | 'SOLD_OUT' | 'RELEASE' | 'RESULT' | 'ENDED'

/** POST /rounds/lobby/join, /heartbeat. idle이면 round 필드는 null이다 */
export interface LobbyResponse {
  scale: 'SMALL'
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
    seats: number
    maxTickets: number
  }
}

export type ResultOutcome = 'CONFIRMED' | 'REFUNDED' | 'CANCELLED' | 'MISSED'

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
  results: { confirmed: number; refunded: number; cancelled: number; missed: number }
  botReaction: { bots: number; min: number; median: number; p90: number; max: number } | null
  top: { label: string; bot: boolean; me: boolean; confirmedAfterMillis: number }[]
}
