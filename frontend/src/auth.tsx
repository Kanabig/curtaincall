import { createContext, useContext, useEffect, useState, type ReactNode } from 'react'
import { api } from './api'
import { onTokenChange, tokenStore } from './api/client'
import type { UserInfo } from './api/types'
import { watchUser } from './userSync'

interface AuthState {
  user: UserInfo | null
  loading: boolean
  logout: () => Promise<void>
}

const Ctx = createContext<AuthState | null>(null)

export function AuthProvider({ children }: { children: ReactNode }) {
  const [user, setUser] = useState<UserInfo | null>(null)
  const [loading, setLoading] = useState(tokenStore.get() !== null)

  useEffect(
    () =>
      watchUser({
        hasToken: () => tokenStore.get() !== null,
        fetchMe: api.me,
        onTokenChange,
        setUser,
        setLoading,
      }),
    [],
  )

  const value: AuthState = {
    user,
    loading,
    logout: async () => {
      await api.logout()
      setUser(null)
    },
  }
  return <Ctx.Provider value={value}>{children}</Ctx.Provider>
}

export function useAuth(): AuthState {
  const v = useContext(Ctx)
  if (!v) throw new Error('AuthProvider가 필요합니다')
  return v
}
