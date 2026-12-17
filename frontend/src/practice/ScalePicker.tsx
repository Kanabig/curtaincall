import { useId } from 'react'
import type { RoundScale } from '../api/types'
import { ROUND_SCALES, SCALE_NAMES } from './roundScale'

interface Props {
  value: RoundScale
  onChange: (scale: RoundScale) => void
  /** 크기 아래에 붙는 설명. 없으면 이름만 한 줄로 늘어놓는다 */
  describe?: (scale: RoundScale) => string | null
}

export default function ScalePicker({ value, onChange, describe }: Props) {
  const id = useId()
  return (
    <fieldset className={describe ? 'scale-picker' : 'scale-picker scale-picker-row'}>
      <legend>라운드 크기</legend>
      {ROUND_SCALES.map((scale) => {
        const desc = describe?.(scale)
        return (
          <label key={scale}>
            <input
              type="radio"
              name={id}
              value={scale}
              checked={value === scale}
              onChange={() => onChange(scale)}
              aria-labelledby={`${id}-${scale}`}
              aria-describedby={desc ? `${id}-${scale}-desc` : undefined}
            />
            <strong id={`${id}-${scale}`}>{SCALE_NAMES[scale]}</strong>
            {desc && <span id={`${id}-${scale}-desc`}>{desc}</span>}
          </label>
        )
      })}
    </fieldset>
  )
}
