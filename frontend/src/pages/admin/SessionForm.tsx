import { useState, type FormEvent, type ReactNode } from 'react'
import { FALLBACK_PRICES, InputError, isEditLocked, parsePrices, pricesFromGrades, toLocalKst, toOffsetKst } from '../../api/admin'
import type { SessionBody, SessionItem } from '../../api/types'
import { todayKst } from '../../calendar'
import { DatePicker } from '../../components/DatePicker'
import { Button } from '../../components/ui'
import { adminErrorMessage } from './errorMessage'

function DateTimeField({
  label,
  value,
  now,
  disabled,
  onChange,
}: {
  label: string
  value: { date: string; time: string }
  now: number
  disabled: boolean
  onChange: (v: { date: string; time: string }) => void
}) {
  return (
    <fieldset className="datetime">
      <legend>{label}(KST)</legend>
      <DatePicker label={label} value={value.date} min={todayKst(now)} disabled={disabled} onChange={(date) => onChange({ ...value, date })} />
      <input type="time" aria-label={`${label} 시간`} value={value.time} disabled={disabled} required onChange={(e) => onChange({ ...value, time: e.target.value })} />
    </fieldset>
  )
}

const split = (iso: string) => {
  const [date = '', time = ''] = toLocalKst(iso).split('T')
  return { date, time }
}

export default function SessionForm({
  session,
  now,
  defaultPrices,
  grades = [],
  gradeValues = {},
  submitLabel,
  extraAction,
  onSubmit,
}: {
  /** 있으면 수정, 없으면 추가 */
  session?: SessionItem
  now: number
  defaultPrices?: string | null
  /** 추가할 때 가격을 받을 등급. 비어 있으면 텍스트로 입력한다 */
  grades?: string[]
  gradeValues?: Record<string, string>
  submitLabel: string
  extraAction?: ReactNode
  onSubmit: (body: Partial<SessionBody>) => Promise<void>
}) {
  const locked = session ? isEditLocked(session.saleOpenAt, now) : false
  const fields = session ? session.prices.map((p) => p.grade) : grades
  const [start, setStart] = useState(session ? split(session.startAt) : { date: '', time: '' })
  const [open, setOpen] = useState(session ? split(session.saleOpenAt) : { date: '', time: '' })
  const [priceText, setPriceText] = useState(defaultPrices ?? FALLBACK_PRICES)
  const [gradePrices, setGradePrices] = useState<Record<string, string>>(
    session ? Object.fromEntries(session.prices.map((p) => [p.grade, String(p.price)])) : gradeValues,
  )
  const [rate, setRate] = useState(session ? String(session.admissionPerSecond) : '100')
  const [maxActive, setMaxActive] = useState(session ? String(session.maxActiveUsers) : '1000')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  function body(): Partial<SessionBody> {
    const limits = { admissionPerSecond: Number(rate), maxActiveUsers: Number(maxActive) }
    if (locked) return limits
    if (!start.date || !open.date) throw new InputError('공연 일시와 판매 오픈의 날짜를 골라 주세요.')
    const prices = fields.length > 0 ? pricesFromGrades(fields, gradePrices) : parsePrices(priceText)
    if (!prices) {
      throw new InputError(
        fields.length > 0 ? '모든 등급의 가격을 1원 이상의 숫자로 입력해 주세요.' : '가격은 "등급 금액" 형식으로 한 줄씩, 등급은 중복 없이 입력해 주세요.',
      )
    }
    return {
      startAt: toOffsetKst(`${start.date}T${start.time}`),
      saleOpenAt: toOffsetKst(`${open.date}T${open.time}`),
      prices,
      ...limits,
    }
  }

  async function submit(e: FormEvent) {
    e.preventDefault()
    setBusy(true)
    setError(null)
    try {
      await onSubmit(body())
    } catch (err) {
      setError(adminErrorMessage(err))
    } finally {
      setBusy(false)
    }
  }

  return (
    <form className="session-form" onSubmit={(e) => void submit(e)}>
      {locked && <p className="banner banner-warn">판매 오픈 10분 전부터는 입장 속도와 활성 상한만 바꿀 수 있어요.</p>}
      <DateTimeField label="공연 일시" value={start} now={now} disabled={locked} onChange={setStart} />
      <DateTimeField label="판매 오픈" value={open} now={now} disabled={locked} onChange={setOpen} />
      {fields.length > 0 ? (
        <fieldset>
          <legend>등급별 가격(원)</legend>
          {fields.map((g) => (
            <label key={g}>
              {g}
              <input type="number" min={1} required disabled={locked} value={gradePrices[g] ?? ''} onChange={(e) => setGradePrices({ ...gradePrices, [g]: e.target.value })} />
            </label>
          ))}
        </fieldset>
      ) : (
        <label>등급별 가격<textarea rows={4} value={priceText} disabled={locked} onChange={(e) => setPriceText(e.target.value)} /></label>
      )}
      <label>초당 입장 수<input type="number" min={1} value={rate} onChange={(e) => setRate(e.target.value)} required /></label>
      <label>활성 사용자 상한<input type="number" min={1} value={maxActive} onChange={(e) => setMaxActive(e.target.value)} required /></label>
      {error && <p role="alert" className="error">{error}</p>}
      <div className="actions">
        {extraAction}
        <Button variant="primary" disabled={busy}>{submitLabel}</Button>
      </div>
    </form>
  )
}
