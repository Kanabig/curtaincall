import { useEffect, useState } from 'react'
import { useParams } from 'react-router-dom'
import { api } from '../api'
import { errorMessage } from '../api/client'
import type { OrderDetail } from '../api/types'
import { useAuth } from '../auth'
import { ResultPanel } from '../components/ResultPanel'
import { entryTokens } from '../entryToken'
import { won } from '../format'
import { holdStore } from '../holdStore'
import { isTerminal, stopsOrderPolling } from '../orderFlow'
import { STALE_AFTER_FAILURES, STALE_NOTICE } from '../readPolicy'
import { useSeats } from '../showInfo'
import { seatSummary } from '../ticket'
import { PRACTICE_PATHS, orderPanel } from './orderMessages'

const POLL_MS = 1500

export default function PracticeOrderPage() {
  const { orderId = '' } = useParams()
  const { user, loading } = useAuth()
  const [order, setOrder] = useState<OrderDetail | null>(null)
  const [error, setError] = useState<unknown>(null)
  const [attempt, setAttempt] = useState(0)
  const [stale, setStale] = useState(false)

  // 주문 ID는 주소에 있어 새로고침해도 같은 주문의 상태를 이어서 본다
  useEffect(() => {
    if (loading || !user) return
    let stopped = false
    let timer: ReturnType<typeof setTimeout> | undefined
    let failures = 0
    const poll = async () => {
      try {
        const o = await api.order(orderId)
        if (stopped) return
        setOrder(o)
        setError(null)
        failures = 0
        setStale(false)
        if (isTerminal(o.status)) {
          holdStore.set(String(o.sessionId), null)
          if (o.status === 'CONFIRMED') entryTokens.clear(String(o.sessionId))
          return
        }
      } catch (e) {
        if (stopped) return
        setError(e)
        // 폴링을 멈추는 오류는 더 갱신되지 않으니 바로 알린다
        const stops = stopsOrderPolling(e)
        if (++failures >= STALE_AFTER_FAILURES || stops) setStale(true)
        if (stops) return
      }
      timer = setTimeout(() => void poll(), POLL_MS)
    }
    void poll()
    return () => {
      stopped = true
      clearTimeout(timer)
    }
  }, [orderId, loading, user, attempt])

  const seats = useSeats(order?.sessionId, order?.seatIds ?? [])

  if (!loading && !user) return <ResultPanel mark="→" title="참가가 필요해요" desc="닉네임을 정하고 연습에 참가해 주세요." primary={{ label: '참가 화면으로', to: PRACTICE_PATHS.entry }} />
  if (error && !order) {
    return (
      <ResultPanel
        role="alert"
        tone="red"
        mark="!"
        title="주문 상태를 불러오지 못했어요"
        desc={errorMessage(error)}
        primary={{ label: '다시 시도', onClick: () => { setError(null); setAttempt(attempt + 1) } }}
        secondary={{ label: '라운드로', to: PRACTICE_PATHS.round }}
      />
    )
  }
  if (!order) return <p role="status">주문 상태를 불러오는 중</p>

  const info = `${seats?.length ? `${seatSummary(seats)} · ` : `${order.seatIds.length}석 · `}${won(order.amount)}`
  const p = orderPanel(order.status, order.sessionId, info, order.failureCode)
  return (
    <>
      {stale && <p role="status" className="banner banner-warn">{STALE_NOTICE}</p>}
      <ResultPanel role={p.role} tone={p.tone} mark={p.mark} title={p.title} desc={p.desc} info={p.info} primary={p.primary} secondary={p.secondary} />
    </>
  )
}
