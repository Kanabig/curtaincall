import type { UserInfo } from './api/types'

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
  const load = () => {
    d.fetchMe()
      .then((u) => {
        if (stopped) return
        loaded = true
        d.setUser(u)
      })
      .catch(() => {
        if (!stopped) d.setUser(null)
      })
      .finally(() => {
        if (!stopped) d.setLoading(false)
      })
  }
  if (d.hasToken()) load()
  const off = d.onTokenChange(() => {
    if (!d.hasToken()) {
      loaded = false
      d.setUser(null)
    } else if (!loaded) {
      d.setLoading(true)
      load()
    }
  })
  return () => {
    stopped = true
    off()
  }
}
