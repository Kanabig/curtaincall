import { useRef, useState } from 'react'
import { WEEKDAYS, fullDate, monthCells, monthTitle, shiftMonth, shortDate } from '../calendar'

/** 날짜 한 개를 고르는 달력 팝오버. value와 min은 'YYYY-MM-DD'. */
export function DatePicker({
  label,
  value,
  min,
  disabled,
  onChange,
}: {
  label: string
  value: string
  min: string
  disabled?: boolean
  onChange: (date: string) => void
}) {
  const [month, setMonth] = useState<string | null>(null)
  const trigger = useRef<HTMLButtonElement>(null)
  const close = () => {
    setMonth(null)
    trigger.current?.focus()
  }
  return (
    <div
      className="datepicker"
      onKeyDown={(e) => {
        if (e.key === 'Escape' && month) {
          e.preventDefault() // 모달 안에서는 달력만 닫는다
          close()
        }
      }}
      onBlur={(e) => {
        if (e.relatedTarget && !e.currentTarget.contains(e.relatedTarget)) setMonth(null)
      }}
    >
      <button
        type="button"
        ref={trigger}
        disabled={disabled}
        aria-haspopup="dialog"
        aria-expanded={month !== null}
        aria-label={`${label} 날짜 ${value ? fullDate(value) : '선택 안 함'}`}
        onClick={() => setMonth(month ? null : (value || min).slice(0, 7))}
      >
        {value ? shortDate(value) : '날짜 선택'}
      </button>
      {month && (
        <div role="dialog" aria-label={`${label} 날짜 고르기`} className="calendar">
          <div className="calendar-head">
            <button type="button" aria-label="이전 달" disabled={month <= min.slice(0, 7)} onClick={() => setMonth(shiftMonth(month, -1))}>‹</button>
            <strong aria-live="polite">{monthTitle(month)}</strong>
            <button type="button" aria-label="다음 달" onClick={() => setMonth(shiftMonth(month, 1))}>›</button>
          </div>
          <div className="calendar-grid">
            {WEEKDAYS.map((w) => (
              <span key={w} aria-hidden="true">{w}</span>
            ))}
            {monthCells(month).map((date, i) =>
              date ? (
                <button
                  type="button"
                  key={date}
                  aria-label={fullDate(date)}
                  aria-pressed={date === value}
                  disabled={date < min}
                  onClick={() => {
                    onChange(date)
                    close()
                  }}
                >
                  {Number(date.slice(8))}
                </button>
              ) : (
                <span key={`blank-${i}`} />
              ),
            )}
          </div>
          <p className="hint">지난 날짜는 고를 수 없어요</p>
        </div>
      )}
    </div>
  )
}
