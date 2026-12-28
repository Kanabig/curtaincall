import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { Link, useLocation, useNavigate, useParams } from 'react-router-dom'
import { api } from '../api'
import { ApiError, errorMessage } from '../api/client'
import type { Hold, SeatInfo, SeatStatus } from '../api/types'
import { Modal } from '../components/Modal'
import SeatCanvas, { gradeColor } from '../components/SeatCanvas'
import { Button } from '../components/ui'
import { entryTokens } from '../entryToken'
import { won } from '../format'
import { holdStore } from '../holdStore'
import { lostSeats, sendAgain } from '../postPolicy'
import { STALE_AFTER_FAILURES, STALE_NOTICE, isTransient, withRetry } from '../readPolicy'
import { acceptStatus, buildLayout, exhaustion, formatCountdown, remainingSeconds, stateOf, toSets, toggleSeat } from '../seatGrid'
import { floorsOf, needsSectionPicker, quotaLeft, rebase, sectionsOf, seatLabel, summarize } from '../seatSections'
import { loadSeatMap } from '../showInfo'
import { usePoll } from '../usePoll'
import { RESTORED_NOTICE, ensureEntry, payingOrder, pickHold, rememberHold, sameSeats } from './myHolds'
import { RELEASED_TITLE } from './releaseView'
import { isUrgent } from './holdTimer'
import { currentRules, roundTitle, sessionScale } from './lobby'
import { queuePath, resultPath } from './paths'
import { PRACTICE_PATHS } from './orderMessages'
import { checkoutStore } from '../orderFlow'
import { serverNow } from '../serverClock'
import { releaseFailure } from './releaseHold'
import {
  EXPIRED_DESC,
  EXPIRED_TITLE,
  ROUND_OVER_DESC,
  ROUND_OVER_TITLE,
  exhaustionText,
  idleNotice,
  limitMessage,
  lostEntryText,
  lostMessage,
  reclaimed,
  releaseMissedMessage,
  roundOver,
} from './seatMessages'

/** 좌석 현황 갱신 주기. reservation 현황 캐시(500ms)보다 길게 둔다. 숨은 탭은 요청하지 않는다 */
const STATUS_POLL_MS = 1000
const ROUND_POLL_MS = 5000
const HOLDS_RETRY_MS = [1000]
/** 화면이 매진을 본 직후에는 queue가 아직 매진을 모를 수 있어, 회수가 확정된 뒤에 확인한다 */
const RECLAIM_CHECK_DELAY_MS = 4000

/** 이 회차에 이미 예매한 좌석 수(취소된 예매는 제외). 한도 표시용이라 못 읽어도 0으로 둔다. 한도는 서버가 지킨다. */
async function loadBooked(sessionId: string): Promise<number> {
  let booked = 0
  for (let page = 0; page < 5; page++) {
    const r = await api.reservations(page)
    for (const x of r.items) if (String(x.sessionId) === sessionId && x.status !== 'CANCELLED') booked += x.seatIds.length
    if (page + 1 >= r.totalPages) break
  }
  return booked
}

export default function PracticeSeatPage() {
  const { sessionId = '' } = useParams()
  const navigate = useNavigate()
  const fromRelease = Boolean((useLocation().state as { released?: boolean } | null)?.released)
  const [seats, setSeats] = useState<SeatInfo[] | null>(null)
  const [mapError, setMapError] = useState<string | null>(null)
  const [mapAttempt, setMapAttempt] = useState(0)
  const statusFailures = useRef(0)
  const [stale, setStale] = useState(false)
  const [status, setStatus] = useState<SeatStatus | null>(null)
  const statusRef = useRef<SeatStatus | null>(null)
  const [selected, setSelected] = useState<number[]>([])
  const selectedRef = useRef<number[]>([])
  // 점유를 요청했지만 결과를 모르는 좌석. 내 점유일 수 있어 빼지 않는다
  const unresolvedRef = useRef<number[]>([])
  // 점유를 요청하거나 해제할 때마다 올린다. 그 전에 보낸 내 점유 조회 응답은 버린다
  const holdEpoch = useRef(0)
  const postingRef = useRef(false)
  const [storedHold, setHold] = useState<Hold | null>(() => holdStore.get(sessionId))
  const [message, setMessage] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const [entered, setEntered] = useState(() => entryTokens.get(sessionId) !== null)
  const [now, setNow] = useState(() => serverNow())
  const [booked, setBooked] = useState(0)
  const [sectionKey, setSectionKey] = useState<string | null>(null)
  const [pickerOpen, setPickerOpen] = useState(true)
  const [floorSel, setFloorSel] = useState<number | null>(null)
  const [expiryAck, setExpiryAck] = useState(false)
  const [lostIds, setLostIds] = useState<number[]>([])
  const [lostEntry, setLostEntry] = useState(false)
  const reclaimChecked = useRef(false)
  const [over, setOver] = useState(false)

  const chooseSeats = useCallback((next: number[]) => {
    selectedRef.current = next
    setSelected(next)
  }, [])

  const backToQueue = useCallback(
    () => {
      entryTokens.clear(sessionId)
      holdStore.set(sessionId, null)
      navigate(queuePath(sessionId), { replace: true, state: { expired: true } })
    },
    [sessionId, navigate],
  )

  // 입장 토큰이 없으면 입장 상태인지 확인해 다시 받는다. 입장 상태가 아니거나 만료 시각이 되면 대기열로 돌려보낸다
  useEffect(() => {
    let stale = false
    let timer: ReturnType<typeof setTimeout> | undefined
    void ensureEntry(sessionId, () => api.queueStatus(sessionId)).then((entry) => {
      if (stale) return
      if (!entry) return backToQueue()
      setEntered(true)
      timer = setTimeout(backToQueue, Math.max(0, entry.expiresAt - serverNow()))
    })
    return () => {
      stale = true
      clearTimeout(timer)
    }
  }, [sessionId, backToQueue])

  useEffect(() => {
    let cancelled = false
    loadSeatMap(sessionId)
      .then((s) => !cancelled && setSeats(s))
      .catch((e) => !cancelled && setMapError(errorMessage(e)))
    return () => {
      cancelled = true
    }
  }, [sessionId, mapAttempt])

  /** 서버에 남은 내 점유를 화면에 되살린다. 조회하지 못했거나 그사이 점유 상태가 바뀌었으면 null */
  const restoreHold = useCallback(async () => {
    const epoch = holdEpoch.current
    const res = await withRetry(() => api.myHolds(sessionId), HOLDS_RETRY_MS).catch(() => null)
    if (!res || epoch !== holdEpoch.current) return null
    const mine = pickHold(res.holds)
    const paying = payingOrder(res.holds)
    if (!mine && paying) {
      navigate(PRACTICE_PATHS.order(paying), { replace: true })
    } else if (mine) {
      rememberHold(sessionId, mine)
      setHold(mine)
      chooseSeats([])
      setLostIds([])
      setExpiryAck(false)
      setMessage(null)
      unresolvedRef.current = []
    } else if (holdStore.get(sessionId)) {
      // 다른 탭에서 해제했다
      holdStore.set(sessionId, null)
      setHold(null)
    }
    return { mine }
  }, [sessionId, chooseSeats, navigate])

  // 들어올 때 한 번 되살린다
  useEffect(() => {
    const t = setTimeout(() => void restoreHold())
    return () => clearTimeout(t)
  }, [restoreHold])

  useEffect(() => {
    let cancelled = false
    loadBooked(sessionId)
      .then((n) => !cancelled && setBooked(n))
      .catch(() => undefined)
    return () => {
      cancelled = true
    }
  }, [sessionId])

  const loadStatus = useCallback(async (alive: () => boolean) => {
    try {
      const next = await api.seatStatus(sessionId)
      if (!alive()) return null
      statusFailures.current = 0
      setStale(false)
      if (!acceptStatus(statusRef.current, next)) return STATUS_POLL_MS
      statusRef.current = next
      setStatus(next)
      // 고르고 있던 좌석을 다른 사람이 먼저 잡았으면 그 좌석만 뺀다
      const taken = new Set([...next.held, ...next.sold])
      // 결과를 모르는 좌석이 잡혀 있으면 내 것인지 먼저 확인한다
      if (!postingRef.current && unresolvedRef.current.some((id) => taken.has(id)) && (await restoreHold())) {
        unresolvedRef.current = unresolvedRef.current.filter((id) => !taken.has(id))
      }
      const lost = lostSeats(selectedRef.current, taken, unresolvedRef.current)
      if (lost.length > 0) {
        chooseSeats(selectedRef.current.filter((id) => !lost.includes(id)))
        setLostIds(lost)
      }
    } catch (e) {
      if (!alive()) return null
      if (!isTransient(e)) setMessage(errorMessage(e))
      // 일시 오류는 다음 주기에 다시 가져오고, 이어지면 낡은 현황이라고 알린다
      if (++statusFailures.current >= STALE_AFTER_FAILURES) setStale(true)
    }
    return STATUS_POLL_MS
  }, [sessionId, chooseSeats, restoreHold])
  const refreshStatus = usePoll(loadStatus, { hidden: 'pause' })

  useEffect(() => {
    const t = setInterval(() => setNow(serverNow()), 1000)
    return () => clearInterval(t)
  }, [])

  // 점유 TTL이 끝나면 화면에서도 해제된 것으로 본다
  const hold = storedHold && Date.parse(storedHold.expiresAt) > now ? storedHold : null
  const holdExpired = storedHold !== null && hold === null
  useEffect(() => {
    if (holdExpired) holdStore.set(sessionId, null)
  }, [holdExpired, sessionId])

  const sets = useMemo(() => toSets(status), [status])
  const sections = useMemo(() => (seats ? sectionsOf(seats, sets) : []), [seats, sets])
  const picker = needsSectionPicker(sections)
  // 구역이 하나면 고를 것이 없다
  const activeKey = picker ? sectionKey : (sections[0]?.key ?? null)
  const active = sections.find((s) => s.key === activeKey) ?? null
  const rebased = useMemo(() => (active ? rebase(active.seats) : null), [active])
  const layout = useMemo(() => (rebased ? buildLayout(rebased.seats) : null), [rebased])
  const rowLabels = useMemo(() => {
    const m = new Map<number, string>()
    for (const s of rebased?.seats ?? []) if (!m.has(s.y)) m.set(s.y, `${s.row}열`)
    return m
  }, [rebased])
  const selectedSet = useMemo(() => new Set(selected), [selected])
  const mine = useMemo(() => new Set(hold?.seatIds ?? []), [hold])
  const grades = useMemo(() => [...new Set((seats ?? []).map((s) => s.grade))], [seats])
  const bySeat = useMemo(() => new Map((seats ?? []).map((s) => [s.seatId, s])), [seats])
  const soldOut = useMemo(() => exhaustion(seats ?? [], sets, hold !== null), [seats, sets, hold])
  const maxTickets = currentRules().maxTickets
  const left = quotaLeft(maxTickets, booked, selected.length)
  const exhausted = exhaustionText(soldOut)
  const maySitIdle = hold || exhausted || over ? null : idleNotice(currentRules().idleReclaimSeconds)

  // 매진 안내가 처음 뜨면 입장 자리가 남아 있는지 한 번만 본다. 조회에 실패하면 기다리라는 문구를 그대로 둔다
  useEffect(() => {
    if (soldOut !== 'SOLD_OUT' || reclaimChecked.current) return
    const t = setTimeout(() => {
      reclaimChecked.current = true
      api
        .queueStatus(sessionId)
        .then((e) => setLostEntry(reclaimed(e)))
        .catch(() => undefined)
    }, RECLAIM_CHECK_DELAY_MS)
    return () => clearTimeout(t)
  }, [soldOut, sessionId])

  // 라운드가 끝나면 결과로 가는 길을 보여 준다
  const checkRound = useMemo(() => {
    if (over) return null
    return async (alive: () => boolean) => {
      try {
        const l = await api.rounds.list()
        if (!alive()) return null
        if (roundOver(l, sessionScale(sessionId))) {
          setOver(true)
          return null
        }
      } catch {
        // 다음 주기에 다시 본다
      }
      return ROUND_POLL_MS
    }
  }, [over, sessionId])
  usePoll(checkRound, { hidden: 'pause', initialDelayMs: ROUND_POLL_MS })

  const onPick = (seatId: number) => {
    if (!seats || hold) return
    const r = toggleSeat(selected, seatId, stateOf(sets, seatId), maxTickets - booked)
    chooseSeats(r.selected)
    setLostIds([])
    setMessage(
      r.rejected === 'LIMIT' ? limitMessage(maxTickets, booked, selected.length) : r.rejected === 'UNAVAILABLE' ? '이미 선택할 수 없는 좌석이에요.' : null,
    )
  }

  const reserve = async () => {
    const entry = entryTokens.get(sessionId)
    if (!entry) return backToQueue()
    setBusy(true)
    setMessage(null)
    try {
      unresolvedRef.current = selected
      holdEpoch.current++
      postingRef.current = true
      const h = await sendAgain(() => api.hold(sessionId, selected, entry.token))
      holdEpoch.current++
      unresolvedRef.current = []
      setLostIds([])
      holdStore.set(sessionId, h)
      setHold(h)
      chooseSeats([])
      setExpiryAck(false)
      setNow(serverNow())
      refreshStatus()
    } catch (e) {
      postingRef.current = false
      if (!isTransient(e)) unresolvedRef.current = []
      if (e instanceof ApiError && e.code === 'ENTRY_TOKEN_INVALID') {
        backToQueue()
        return
      }
      // 이미 점유됐다는 좌석이나 한도를 채운 좌석이 앞서 놓친 내 점유일 수 있다
      if (e instanceof ApiError && (e.code === 'SEAT_ALREADY_HELD' || e.code === 'PURCHASE_LIMIT_EXCEEDED')) {
        const mine = (await restoreHold())?.mine
        if (mine) {
          setMessage(sameSeats(mine.seatIds, selected) ? null : RESTORED_NOTICE)
          refreshStatus()
          return
        }
      }
      if (e instanceof ApiError && e.code === 'SEAT_ALREADY_HELD') {
        // 충돌한 좌석을 선택에서 빼고 판매 상태를 바로 다시 받는다
        const lost = new Set(Array.isArray(e.problem.seatIds) ? (e.problem.seatIds as number[]) : [])
        chooseSeats(selectedRef.current.filter((id) => !lost.has(id)))
        setLostIds([...lost])
        refreshStatus()
        return
      }
      setMessage(errorMessage(e))
      // 결과를 모르면 조회로 확인한다
      if (isTransient(e)) void restoreHold()
    } finally {
      postingRef.current = false
      setBusy(false)
    }
  }

  const release = async () => {
    if (!hold) return
    setBusy(true)
    holdEpoch.current++
    let keepHold = false
    try {
      await api.releaseHold(hold.holdId)
    } catch (e) {
      const failure = releaseFailure(e, checkoutStore.get(hold.holdId))
      keepHold = failure.keepHold
      if (failure.showError) setMessage(errorMessage(e))
      if (failure.to) navigate(failure.to)
    } finally {
      if (!keepHold) {
        holdStore.set(sessionId, null)
        setHold(null)
      }
      holdEpoch.current++
      // 점유가 더 남아 있으면 이어서 보여 준다
      if (!keepHold) void restoreHold()
      setBusy(false)
      refreshStatus()
    }
  }

  const back = '/round'
  const entryLeft = remainingSeconds(entryTokens.get(sessionId)?.expiresAt ?? 0, now)

  if (!seats) {
    if (!mapError) return <p>좌석 배치를 불러오는 중</p>
    return (
      <div role="alert">
        <p className="error">{mapError}</p>
        <Button onClick={() => { setMapError(null); setMapAttempt(mapAttempt + 1) }}>다시 시도</Button>
      </div>
    )
  }
  if (sections.length === 0) return <p>이 회차의 좌석 배치가 아직 없어요.</p>

  const chosen = selected.map((id) => bySeat.get(id)).filter((s): s is SeatInfo => Boolean(s))
  const total = chosen.reduce((sum, s) => sum + s.price, 0)
  const floors = floorsOf(sections)
  const floorNow = floors.find((f) => f.floor === (floorSel ?? active?.floor ?? floors[0]?.floor)) ?? floors[0]
  const lostLabels = lostIds.map((id) => bySeat.get(id)).filter((x): x is SeatInfo => Boolean(x)).map(seatLabel)
  const lostText = fromRelease ? releaseMissedMessage(lostLabels) : lostMessage(lostLabels)
  const showPicker = picker && (pickerOpen || !active)

  return (
    <div className="seat-page">
      <header className="seat-header">
        <Link to={back} aria-label="라운드로">←</Link>
        <div>
          <h1>좌석 선택</h1>
          <span>{roundTitle(sessionId)} · 1인 {maxTickets}매까지</span>
        </div>
        <span className="entry-time">입장 시간 {formatCountdown(entryLeft)}</span>
      </header>

      {picker && active && !pickerOpen && (
        <button type="button" className="section-fold" aria-expanded="false" aria-label={`층과 구역 다시 고르기, 지금 ${active.floor}층 ${active.section}구역`} onClick={() => setPickerOpen(true)}>
          <span>{active.floor}층</span>
          <strong>{active.section}구역</strong>
          <span>{active.left}석 남음</span>
          <span className="fold-action">구역 바꾸기 ▾</span>
        </button>
      )}

      <div className="seat-layout">
        <section className="seat-main" aria-label={active ? `${active.floor}층 ${active.section}구역 좌석` : '좌석'}>
          {stale && <p role="status" className="banner banner-warn">{STALE_NOTICE}</p>}
          {active && layout ? (
            <>
              {fromRelease && !hold && !exhausted && !over && lostIds.length === 0 && (
                <div role="status" className="banner banner-warn seat-exhausted">
                  <strong>{RELEASED_TITLE}</strong>
                  <span>입장 시간 안에 좌석을 골라 점유해 주세요. 먼저 잡는 사람이 가져가요.</span>
                </div>
              )}
              {over || lostEntry ? (
                <div role="status" className="banner banner-warn seat-exhausted">
                  <strong>{over ? ROUND_OVER_TITLE : lostEntryText(booked).title}</strong>
                  <span>{over ? ROUND_OVER_DESC : lostEntryText(booked).desc}</span>
                  <Link className="btn btn-primary" to={resultPath}>결과 보기</Link>
                </div>
              ) : (
                exhausted && (
                  <div role="status" className="banner banner-warn seat-exhausted">
                    <strong>{exhausted.title}</strong>
                    <span>{exhausted.desc}</span>
                  </div>
                )
              )}
              {maySitIdle && <p className="hint">{maySitIdle}</p>}
              <div className="stage">무대</div>
              <SeatCanvas
                key={active.key}
                layout={layout}
                sets={sets}
                selected={selectedSet}
                mine={mine}
                grades={grades}
                rowLabels={rowLabels}
                origin={{ x: rebased?.minX ?? 0, y: rebased?.minY ?? 0 }}
                hint="마우스 휠로 확대·축소, 끌어서 이동. 터치는 두 손가락으로 벌리거나 두 번 탭해 확대해요."
                onPick={onPick}
              />
              <ul className="legend">
                {grades.length > 1 ? (
                  grades.map((g) => (
                    <li key={g}><i style={{ background: gradeColor(grades, g) }} />{g} {won(seats?.find((s) => s.grade === g)?.price ?? 0)}</li>
                  ))
                ) : (
                  <li><i style={{ background: 'var(--seat-ok)' }} />선택 가능</li>
                )}
                <li><i style={{ background: 'var(--accent)' }} />선택함</li>
                <li><i style={{ background: 'var(--seat-sold)' }} />판매됨</li>
                <li><i className="lg-wheel" />휠체어석</li>
                <li><i className="lg-held" />점유 중</li>
                {hold && <li><i style={{ background: '#15803d' }} />내 점유</li>}
              </ul>
            </>
          ) : (
            <p className="empty-box">층과 구역을 골라 주세요.</p>
          )}
        </section>

        <aside className="seat-side" aria-label="층, 구역, 선택한 좌석">
          {showPicker && (
            <div className="section-picker">
              {floors.length > 1 && (
                <div role="group" aria-label="층" className="floor-tabs">
                  {floors.map((f) => (
                    <button key={f.floor} type="button" aria-pressed={f.floor === floorNow?.floor} onClick={() => setFloorSel(f.floor)}>
                      <strong>{f.floor}층</strong>
                      <span>{f.left}석 남음</span>
                    </button>
                  ))}
                </div>
              )}
              {floorNow && (
                <>
                  <p className="picker-title">
                    <strong>{floorNow.floor}층</strong> <span>{floorNow.left}석 남음 · 구역을 골라 주세요</span>
                  </p>
                  <div className="stage small">무대</div>
                  <div className="section-grid">
                    {floorNow.sections.map((s) => (
                      <button
                        key={s.key}
                        type="button"
                        aria-pressed={s.key === activeKey}
                        aria-label={`${s.floor}층 ${s.section}구역 ${s.left}석 남음${s.key === activeKey ? ' 선택함' : ''}`}
                        onClick={() => {
                          setSectionKey(s.key)
                          setPickerOpen(false)
                        }}
                      >
                        <strong>{s.section}</strong>
                        <span>{s.left}석</span>
                      </button>
                    ))}
                  </div>
                </>
              )}
            </div>
          )}

          <div className="selection">
            {hold ? (
              <>
                <p className="sel-head"><strong>점유한 좌석 {hold.seatIds.length}석</strong> <span>점유 남은 시간 <strong className={isUrgent(remainingSeconds(Date.parse(hold.expiresAt), now), currentRules().holdSeconds) ? 'hold-urgent' : undefined}>{formatCountdown(remainingSeconds(Date.parse(hold.expiresAt), now))}</strong></span></p>
                <div className="sel-actions">
                  <button type="button" className="btn" disabled={busy} onClick={() => void release()}>점유 해제</button>
                  <Button variant="primary" disabled={busy} onClick={() => navigate(`/sessions/${sessionId}/checkout`)}>결제하기</Button>
                </div>
              </>
            ) : (
              <>
                <p className="sel-head">
                  <strong>선택한 좌석</strong>{' '}
                  <span>
                    {booked > 0 && `확보 ${booked}석 · `}선택 {selected.length}석 · 남은 {left}매
                  </span>
                </p>
                {chosen.length === 0 && <p className="hint">고른 좌석이 없어요.</p>}
                <ul className="sel-list">
                  {chosen.map((s) => (
                    <li key={s.seatId}><span>{seatLabel(s)} · {s.grade}</span><span>{won(s.price)}</span></li>
                  ))}
                </ul>
                {chosen.length > 0 && <p className="sel-total"><span>합계</span> <strong>{won(total)}</strong></p>}
                <p className="sel-summary hint">{summarize(chosen)}</p>
                <Button variant="primary" className="btn-block" disabled={busy || !entered || selected.length === 0} onClick={() => void reserve()}>
                  {selected.length > 0 ? `${selected.length}석 선택 완료` : '좌석을 골라 주세요'}
                </Button>
                <p className="hint">선택 완료하면 점유 시간 동안 다른 참가자가 고를 수 없어요. 시간 안에 결제하지 않으면 좌석이 풀려요.</p>
              </>
            )}
          </div>
        </aside>
      </div>

      {(lostText || message) && <div role="status" className="seat-toast">{lostText ?? message}</div>}
      {holdExpired && !expiryAck && (
        <Modal
          title={EXPIRED_TITLE}
          role="alertdialog"
          onClose={() => {
            setExpiryAck(true)
            setHold(null)
          }}
        >
          <p>{EXPIRED_DESC}</p>
          <div className="actions">
            <Button
              variant="primary"
              onClick={() => {
                setExpiryAck(true)
                setHold(null)
              }}
            >
              좌석 다시 고르기
            </Button>
          </div>
        </Modal>
      )}
    </div>
  )
}
