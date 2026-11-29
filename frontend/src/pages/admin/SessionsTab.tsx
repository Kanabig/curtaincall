import { useCallback, useEffect, useRef, useState } from 'react'
import { useSearchParams } from 'react-router-dom'
import { api } from '../../api'
import { defaultPrices, gradeDefaults, isEditLocked } from '../../api/admin'
import type { PerformanceDetail, PerformanceItem, SessionItem } from '../../api/types'
import { Modal } from '../../components/Modal'
import { Badge, Button, EmptyState } from '../../components/ui'
import { SALE_LABEL, SALE_TONE, formatDateTime } from '../../format'
import SessionForm from './SessionForm'
import { adminErrorMessage } from './errorMessage'

/** 등록한 공연 전체. 서버 한 페이지(100건)를 넘으면 이어서 읽는다. */
async function allPerformances(): Promise<PerformanceItem[]> {
  const all: PerformanceItem[] = []
  for (let page = 0; ; page++) {
    const p = await api.admin.performances(page)
    all.push(...p.content)
    if (p.content.length === 0 || all.length >= p.totalElements) return all
  }
}

type Dialog = { kind: 'edit' | 'delete' | 'suspend'; session: SessionItem }

export default function SessionsTab() {
  const [params, setParams] = useSearchParams()
  const perfId = params.get('performance') ?? ''
  const [list, setList] = useState<PerformanceItem[]>([])
  // 렌더 중에 시계를 읽지 않도록 불러온 시점의 시각을 같이 들고 있는다
  const [loaded, setLoaded] = useState<{ perf: PerformanceDetail; now: number } | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [notice, setNotice] = useState<string | null>(null)
  const [dialog, setDialog] = useState<Dialog | null>(null)
  /** 회차를 추가하면 올려서 입력 폼을 비운다 */
  const [added, setAdded] = useState(0)

  useEffect(() => {
    allPerformances().then(setList, (e) => setError(adminErrorMessage(e)))
  }, [])

  // 지금 고른 공연. 늦게 도착한 다른 공연의 응답은 버린다
  const selected = useRef(perfId)
  const load = useCallback(
    (id: string) =>
      api.performance(id).then(
        (perf) => {
          if (selected.current !== id) return
          setLoaded({ perf, now: Date.now() })
          setError(null)
        },
        (e) => {
          if (selected.current === id) setError(adminErrorMessage(e))
        },
      ),
    [],
  )

  useEffect(() => {
    selected.current = perfId
    if (perfId) void load(perfId)
  }, [perfId, load])

  // 다른 공연을 고른 직후에는 이전 공연을 보여 주지 않는다
  const current = loaded && String(loaded.perf.id) === perfId ? loaded : null
  const perf = current?.perf

  /** 대화상자를 닫고 결과를 알린 뒤 목록을 다시 읽는다. */
  async function finish(message: string) {
    setDialog(null)
    setNotice(message)
    await load(perfId)
  }

  return (
    <>
      <label className="perf-select">
        판매 공연
        <select
          value={perfId}
          onChange={(e) => {
            setNotice(null)
            setError(null)
            setParams(e.target.value ? { performance: e.target.value } : {})
          }}
        >
          <option value="">공연을 선택하세요</option>
          {list.map((p) => (
            <option key={p.id} value={p.id}>{p.name} ({p.startDate})</option>
          ))}
        </select>
      </label>
      {notice && <p role="status" className="banner banner-success">{notice}</p>}
      {error && <p role="alert" className="error">{error}</p>}
      {current && perf && (
        <div className="session-layout">
          <section aria-label="회차 목록">
            <h2>{perf.name}</h2>
            {perf.sessions.length === 0 ? (
              <EmptyState title="등록한 회차가 없어요" />
            ) : (
              <table className="admin-table session-table">
                <thead>
                  <tr>
                    <th>공연 일시</th>
                    <th>판매 오픈</th>
                    <th>상태</th>
                    <th>입장 속도 · 상한</th>
                    <th>관리</th>
                  </tr>
                </thead>
                <tbody>
                  {perf.sessions.map((s) => {
                    const opened = new Date(s.saleOpenAt).getTime() <= current.now
                    return (
                      <tr key={s.id}>
                        <td>{formatDateTime(s.startAt)}</td>
                        <td>{formatDateTime(s.saleOpenAt)}</td>
                        <td><Badge tone={SALE_TONE[s.saleState]}>{SALE_LABEL[s.saleState]}</Badge></td>
                        <td>{s.admissionPerSecond}명/초 · {s.maxActiveUsers}명</td>
                        <td>
                          <div className="actions">
                            <Button type="button" onClick={() => setDialog({ kind: 'edit', session: s })}>
                              {isEditLocked(s.saleOpenAt, current.now) ? '속도 수정' : '수정'}
                            </Button>
                            {s.saleState === 'ON_SALE' && (
                              <Button type="button" variant="danger" onClick={() => setDialog({ kind: 'suspend', session: s })}>판매 중지</Button>
                            )}
                            {!opened && (
                              <Button type="button" variant="danger" onClick={() => setDialog({ kind: 'delete', session: s })}>삭제</Button>
                            )}
                          </div>
                        </td>
                      </tr>
                    )
                  })}
                </tbody>
              </table>
            )}
            <p className="hint">판매 오픈 10분 전부터는 입장 속도와 활성 상한만 바꿀 수 있어요. 오픈 뒤에는 삭제 대신 판매 중지만 돼요.</p>
          </section>
          <aside aria-label="회차 추가" className="card">
            <h2>회차 추가</h2>
            <SessionForm
              key={`${perf.id}-${added}`}
              now={current.now}
              defaultPrices={defaultPrices(perf.sessions)}
              grades={perf.grades}
              gradeValues={gradeDefaults(perf.grades, perf.sessions)}
              submitLabel="회차 등록"
              onSubmit={async (body) => {
                setNotice(null)
                await api.admin.createSession(perf.id, body as Required<typeof body>)
                setAdded((n) => n + 1)
                await finish('회차를 등록했습니다.')
              }}
            />
          </aside>
        </div>
      )}
      {current && perf && dialog?.kind === 'edit' && (
        <Modal title="회차 수정" onClose={() => setDialog(null)}>
          <p className="hint">{perf.name} · {formatDateTime(dialog.session.startAt)}</p>
          <SessionForm
            session={dialog.session}
            now={current.now}
            submitLabel="저장"
            extraAction={<Button type="button" onClick={() => setDialog(null)}>돌아가기</Button>}
            onSubmit={async (body) => {
              await api.admin.updateSession(dialog.session.id, body)
              await finish('저장했습니다.')
            }}
          />
        </Modal>
      )}
      {perf && dialog && dialog.kind !== 'edit' && (
        <ConfirmDialog
          kind={dialog.kind}
          target={`${perf.name} · ${formatDateTime(dialog.session.startAt)} · 판매 오픈 ${formatDateTime(dialog.session.saleOpenAt)}`}
          onClose={() => setDialog(null)}
          onConfirm={async () => {
            if (dialog.kind === 'delete') {
              await api.admin.deleteSession(dialog.session.id)
              await finish('삭제했습니다.')
            } else {
              await api.admin.suspendSession(dialog.session.id)
              await finish('판매를 중지했습니다.')
            }
          }}
        />
      )}
    </>
  )
}

const CONFIRM = {
  delete: {
    title: '이 회차를 삭제할까요?',
    effect: ['판매가 열리기 전이라 예매가 없어 삭제할 수 있어요.', '삭제하면 되돌릴 수 없어요.'],
    action: '회차 삭제',
  },
  suspend: {
    title: '이 회차의 판매를 중지할까요?',
    effect: ['새 판매만 막아요.', '기존 예매는 유지돼요. 취소·환불은 기존 기준대로 할 수 있어요.'],
    action: '판매 중지',
  },
}

function ConfirmDialog({
  kind,
  target,
  onClose,
  onConfirm,
}: {
  kind: 'delete' | 'suspend'
  target: string
  onClose: () => void
  onConfirm: () => Promise<void>
}) {
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const { title, effect, action } = CONFIRM[kind]

  async function confirm() {
    setBusy(true)
    setError(null)
    try {
      await onConfirm()
    } catch (e) {
      setError(adminErrorMessage(e))
      setBusy(false)
    }
  }

  return (
    <Modal title={title} role="alertdialog" onClose={onClose}>
      <p><strong>{target}</strong></p>
      {effect.map((line) => (
        <p key={line}>{line}</p>
      ))}
      {error && <p role="alert" className="error">{error}</p>}
      <div className="actions">
        <Button type="button" autoFocus onClick={onClose}>돌아가기</Button>
        <Button type="button" variant="danger" disabled={busy} onClick={() => void confirm()}>{action}</Button>
      </div>
    </Modal>
  )
}
