import { useCallback, useEffect, useRef, useState, type ReactNode } from 'react'
import { api } from '../../api'
import { quotaShortage } from '../../api/admin'
import { ApiError } from '../../api/client'
import type { KopisRun, KopisSyncStatus } from '../../api/types'
import { Button } from '../../components/ui'
import { adminErrorMessage } from './errorMessage'

const POLL_MS = 2000

type Notice = { tone: 'success' | 'warn' | 'danger' | 'neutral'; title: string; body: string }

function resultNotice(run: KopisRun): Notice {
  const counts = `목록 ${run.listed}건, 상세 ${run.detailsFetched}건을 받았고 KOPIS 호출 ${run.calls}회를 썼어요.`
  if (run.status === 'SUCCESS') return { tone: 'success', title: '동기화가 끝났어요', body: counts }
  if (run.status === 'PARTIAL') {
    return { tone: 'warn', title: '일부만 동기화했어요', body: `${counts} 남은 공연은 다음 동기화에서 이어 받아요.` }
  }
  return {
    tone: 'danger',
    title: '동기화하지 못했어요',
    body: `이미 받은 공연 정보는 그대로 두었어요.${run.error ? ` (${run.error})` : ''}`,
  }
}

function Banner({ tone, title, body, children }: Notice & { children?: ReactNode }) {
  return (
    <div className={`banner banner-${tone}`} role={tone === 'danger' ? 'alert' : 'status'}>
      <strong>{title}</strong>
      <span>{body}</span>
      {children}
    </div>
  )
}

/** KOPIS 남은 호출 수와 수동 동기화. 시작한 뒤에는 실행이 끝날 때까지 상태를 다시 읽는다. */
export default function SyncPanel({ onSynced }: { onSynced: () => void }) {
  const [status, setStatus] = useState<KopisSyncStatus | null>(null)
  const [confirming, setConfirming] = useState(false)
  const [starting, setStarting] = useState(false)
  /** 결과를 기다리는 실행 ID */
  const [watching, setWatching] = useState<number | null>(null)
  const [notice, setNotice] = useState<Notice | null>(null)
  const [tick, setTick] = useState(0)
  const [unreachable, setUnreachable] = useState(false)
  const loaded = useRef(false)
  const synced = useRef(onSynced)
  useEffect(() => {
    synced.current = onSynced
  })

  const apply = useCallback((s: KopisSyncStatus, runId: number | null) => {
    loaded.current = true
    setUnreachable(false)
    setStatus(s)
    const run = s.lastRun
    if (runId === null) {
      // 화면을 열었을 때 이미 돌고 있으면 그 결과를 기다린다
      if (run?.status === 'RUNNING') setWatching(run.id)
    } else if (run && run.id >= runId && run.status !== 'RUNNING') {
      setWatching(null)
      setNotice(resultNotice(run))
      synced.current()
    }
  }, [])

  useEffect(() => {
    let stale = false
    const timer = setTimeout(
      () => {
        api.admin.syncStatus().then(
          (s) => {
            if (stale) return
            apply(s, watching)
            if (watching !== null) setTick((t) => t + 1)
          },
          () => {
            if (stale) return
            // 결과를 기다리는 중이거나 한 번도 못 읽었으면 다음 주기에 다시 읽는다
            if (!loaded.current) setUnreachable(true)
            if (watching !== null || !loaded.current) setTick((t) => t + 1)
          },
        )
      },
      tick === 0 ? 0 : POLL_MS,
    )
    return () => {
      stale = true
      clearTimeout(timer)
    }
  }, [watching, tick, apply])

  async function start() {
    setConfirming(false)
    setStarting(true)
    setNotice(null)
    try {
      const { runId } = await api.admin.syncKopis()
      setTick(0)
      setWatching(runId)
    } catch (e) {
      const code = e instanceof ApiError ? e.code : null
      if (code === 'KOPIS_SYNC_IN_PROGRESS') {
        setNotice({ tone: 'neutral', title: '이미 동기화하고 있어요', body: '지금 실행이 끝난 뒤에 다시 시작할 수 있어요.' })
      } else if (code !== 'KOPIS_QUOTA_LOW') {
        setNotice({ tone: 'danger', title: '동기화를 시작하지 못했어요', body: adminErrorMessage(e) })
      }
      // 남은 호출 수와 실행 상태를 다시 읽으면 부족·진행 중 안내가 맞춰진다
      await api.admin.syncStatus().then((s) => apply(s, null), () => undefined)
    } finally {
      setStarting(false)
    }
  }

  const running = starting || watching !== null
  const shortage = status ? quotaShortage(status) : null
  return (
    <section aria-label="KOPIS 동기화" className="sync">
      <div className="sync-bar">
        <span>
          {!status
            ? unreachable
              ? 'KOPIS 호출 현황을 불러오지 못해 다시 시도하는 중'
              : 'KOPIS 호출 현황을 불러오는 중'
            : status.metered
              ? `KOPIS 오늘 남은 호출 ${status.remaining}/${status.dailyLimit}`
              : 'KOPIS fixture 모드 (호출 한도 없음)'}
        </span>
        <Button type="button" disabled={!status || running || confirming || shortage !== null} onClick={() => setConfirming(true)}>
          수동 동기화
        </Button>
      </div>
      {confirming && status && (
        <Banner
          tone="neutral"
          title="수동 동기화를 시작할까요?"
          body={
            status.metered
              ? `이번 동기화에 KOPIS 호출을 최대 ${status.syncMaxCalls}회 써요. 오늘 남은 호출은 ${status.remaining}/${status.dailyLimit}이에요.`
              : 'fixture 데이터를 다시 읽어요.'
          }
        >
          <div className="actions">
            <Button type="button" onClick={() => setConfirming(false)}>돌아가기</Button>
            <Button type="button" variant="primary" onClick={() => void start()}>동기화 시작</Button>
          </div>
        </Banner>
      )}
      {running && <Banner tone="neutral" title="동기화하고 있어요" body="끝나면 결과를 여기서 알려 드려요." />}
      {!running && notice && <Banner {...notice} />}
      {!running && status && shortage === 'low' && (
        <Banner
          tone="warn"
          title="남은 호출이 부족해 동기화를 시작할 수 없어요"
          body={`오늘 남은 호출 ${status.remaining}회가 한 번의 동기화 상한 ${status.syncMaxCalls}회보다 적어요. 지금 보이는 공연 정보로 등록은 계속할 수 있어요.`}
        />
      )}
      {!running && status && shortage === 'exhausted' && (
        <Banner
          tone="warn"
          title="오늘 쓸 수 있는 KOPIS 호출을 모두 썼어요"
          body={`하루 ${status.dailyLimit}회 한도라 내일 다시 동기화할 수 있어요. 지금 보이는 공연 정보로 등록은 계속할 수 있어요.`}
        />
      )}
    </section>
  )
}
