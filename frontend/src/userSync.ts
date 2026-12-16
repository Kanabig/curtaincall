import { ApiError } from './api/client'
import type { UserInfo } from './api/types'

export const RETRY_MS = 3000

// 429·5xx·네트워크 오류. 로그아웃으로 보지 않고 다시 받는다
const isTransient = (e: unknown) => !(e instanceof ApiError) || e.status === 429 || e.status >= 500

export interface UserSyncDeps {
  hasToken: () => boolean
  fetchMe: () => Promise<UserInfo>
  onTokenChange: (listener: () => void) => () => void
  setUser: (user: UserInfo | null) => void
  setLoading: (loading: boolean) => void
}

/**
 * 토큰이 있으면 사용자 정보를 받아 둔다. 마운트 뒤에 토큰이 생기는 경우(화면 이동 중 게스트 참가)도
 * 같은 방식으로 받고, 토큰이 지워지면 사용자를 비운다. 반환값은 구독 해제 함수다.
 */
export function watchUser(d: UserSyncDeps): () => void {
  let loaded = false
  let stopped = false
  // 토큰이 지워질 때 올려, 그 전에 보낸 응답이 늦게 와도 사용자를 다시 채우지 않는다
  let gen = 0
  let retry: ReturnType<typeof setTimeout> | undefined
  const load = () => {
    clearTimeout(retry)
    const mine = gen
    d.fetchMe()
      .then((u) => {
        if (stopped || mine !== gen) return
        loaded = true
        d.setUser(u)
      })
      .then(() => {
        if (!stopped && mine === gen) d.setLoading(false)
      })
      .catch((e) => {
        if (stopped || mine !== gen) return
        if (isTransient(e) && d.hasToken()) {
          // 불러오는 중으로 두고 다시 시도한다
          clearTimeout(retry)
          retry = setTimeout(load, RETRY_MS)
          return
        }
        d.setUser(null)
        d.setLoading(false)
      })
  }
  if (d.hasToken()) load()
  const off = d.onTokenChange(() => {
    if (!d.hasToken()) {
      gen++
      clearTimeout(retry)
      loaded = false
      d.setLoading(false)
      d.setUser(null)
    } else if (!loaded) {
      d.setLoading(true)
      load()
    }
  })
  return () => {
    stopped = true
    clearTimeout(retry)
    off()
  }
}
