// 날짜는 'YYYY-MM-DD' 문자열로 다룬다. 브라우저 시간대의 영향을 받지 않게 계산은 UTC로 한다.

const WEEKDAYS = ['일', '월', '화', '수', '목', '금', '토']

const parts = (date: string) => date.split('-').map(Number) as [number, number, number]
const utc = (y: number, m: number, d: number) => new Date(Date.UTC(y, m - 1, d))

export function todayKst(now: number = Date.now()): string {
  return new Date(now + 9 * 3_600_000).toISOString().slice(0, 10)
}

/** 'YYYY-MM'에서 delta개월 이동. */
export function shiftMonth(month: string, delta: number): string {
  const [y, m] = month.split('-').map(Number)
  return utc(y, m + delta, 1).toISOString().slice(0, 7)
}

/** 일요일부터 시작하는 달력 칸. 첫 주의 빈 칸은 null. */
export function monthCells(month: string): (string | null)[] {
  const [y, m] = month.split('-').map(Number)
  const lead = utc(y, m, 1).getUTCDay()
  const days = utc(y, m + 1, 0).getUTCDate()
  return [
    ...Array<null>(lead).fill(null),
    ...Array.from({ length: days }, (_, i) => `${month}-${String(i + 1).padStart(2, '0')}`),
  ]
}

export function monthTitle(month: string): string {
  const [y, m] = month.split('-').map(Number)
  return `${y}년 ${m}월`
}

/** "11월 27일 (금)" */
export function shortDate(date: string): string {
  const [y, m, d] = parts(date)
  return `${m}월 ${d}일 (${WEEKDAYS[utc(y, m, d).getUTCDay()]})`
}

/** 스크린 리더용 "2026년 11월 27일 금요일" */
export function fullDate(date: string): string {
  const [y, m, d] = parts(date)
  return `${y}년 ${m}월 ${d}일 ${WEEKDAYS[utc(y, m, d).getUTCDay()]}요일`
}

export { WEEKDAYS }
