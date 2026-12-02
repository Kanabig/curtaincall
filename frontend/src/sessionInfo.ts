import { useEffect, useState } from 'react'
import { api } from './api'
import { slotLabel } from './sessionCards'

export interface SessionTitle {
  performanceId: number
  /** 공연명 · 11.25(수) 20:00 */
  title: string
}

/** 화면 머리글용 공연명·회차 시각. 못 받아도 화면은 그대로 동작한다. */
export function useSessionTitle(sessionId: string): SessionTitle | null {
  const [info, setInfo] = useState<{ id: string; value: SessionTitle } | null>(null)
  useEffect(() => {
    let stale = false
    api
      .session(sessionId)
      .then(async (s) => {
        const p = await api.performance(String(s.performanceId))
        if (!stale) setInfo({ id: sessionId, value: { performanceId: s.performanceId, title: `${p.name} · ${slotLabel(s.startAt)}` } })
      })
      .catch(() => undefined)
    return () => {
      stale = true
    }
  }, [sessionId])
  return info?.id === sessionId ? info.value : null
}
