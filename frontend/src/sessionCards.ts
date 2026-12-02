import type { SessionItem } from './api/types'

const KST = 'Asia/Seoul'
const WEEKDAY = ['일', '월', '화', '수', '목', '금', '토']

function kstParts(iso: string) {
  const parts = new Intl.DateTimeFormat('en-GB', {
    timeZone: KST,
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    weekday: 'short',
    hourCycle: 'h23',
  }).formatToParts(new Date(iso))
  const get = (t: string) => parts.find((p) => p.type === t)?.value ?? ''
  const wd = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'].indexOf(get('weekday'))
  return { month: get('month'), day: get('day'), hour: get('hour'), minute: get('minute'), weekday: WEEKDAY[wd] ?? '' }
}

/** 11.25(수) */
export function dayLabel(iso: string): string {
  const p = kstParts(iso)
  return `${p.month}.${p.day}(${p.weekday})`
}

/** 11.25 수 — 날짜 칩 */
export function dayChip(iso: string): string {
  const p = kstParts(iso)
  return `${p.month}.${p.day} ${p.weekday}`
}

/** 11.25(수) 20:00 */
export function slotLabel(iso: string): string {
  const p = kstParts(iso)
  return `${p.month}.${p.day}(${p.weekday}) ${p.hour}:${p.minute}`
}

/** 날짜 칩별로 묶는다. 입력은 시작 시각순이고 그 순서를 유지한다. */
export function groupByDay(sessions: SessionItem[]): { key: string; label: string; sessions: SessionItem[] }[] {
  const groups: { key: string; label: string; sessions: SessionItem[] }[] = []
  for (const s of sessions) {
    const label = dayChip(s.startAt)
    const g = groups.find((x) => x.key === label)
    if (g) g.sessions.push(s)
    else groups.push({ key: label, label, sessions: [s] })
  }
  return groups
}

/** 10:42:17. 24시간이 넘으면 일수를 앞에 붙인다. */
export function formatOpenCountdown(seconds: number): string {
  const s = Math.max(0, Math.floor(seconds))
  const d = Math.floor(s / 86400)
  const h = Math.floor((s % 86400) / 3600)
  const m = Math.floor((s % 3600) / 60)
  const sec = s % 60
  const two = (n: number) => String(n).padStart(2, '0')
  const hms = `${two(h)}:${two(m)}:${two(sec)}`
  return d > 0 ? `${d}일 ${hms}` : hms
}

export interface SessionCard {
  tone: 'success' | 'warn' | 'danger' | 'neutral'
  stateLabel: string
  /** 버튼이 없으면 null */
  action: { label: string; enabled: boolean; kind: 'primary' | 'outline' | 'off' }
  note: string | null
  countdown: boolean
}

/** 회차 카드의 상태별 표시. 판매 중지는 상태와 함께 받아 버튼을 끈다. */
export function cardOf(s: SessionItem): SessionCard {
  switch (s.saleState) {
    case 'ON_SALE':
      return { tone: 'success', stateLabel: '판매 중', action: { label: '예매하기', enabled: true, kind: 'primary' }, note: null, countdown: false }
    case 'SCHEDULED':
      return {
        tone: 'warn',
        stateLabel: '판매 예정',
        action: { label: '오픈 대기', enabled: true, kind: 'outline' },
        note: `${slotLabel(s.saleOpenAt)} 오픈`,
        countdown: true,
      }
    case 'SUSPENDED':
      return {
        tone: 'danger',
        stateLabel: '판매 중지',
        action: { label: '예매할 수 없어요', enabled: false, kind: 'off' },
        note: '새 예매를 받지 않아요. 이미 예매한 분의 예매는 그대로예요',
        countdown: false,
      }
    default:
      return { tone: 'neutral', stateLabel: '판매 종료', action: { label: '예매할 수 없어요', enabled: false, kind: 'off' }, note: '지난 회차', countdown: false }
  }
}

/** 가격표를 "일반석 15,000원" 목록으로. 같은 가격이면 하나로 줄이지 않는다. */
export function minPrice(sessions: SessionItem[]): number | null {
  const all = sessions.flatMap((s) => s.prices.map((p) => p.price))
  return all.length ? Math.min(...all) : null
}
