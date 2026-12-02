/** 로그인 전에 보던 주소. 같은 사이트 안의 경로만 받는다 */
export function returnPath(state: unknown): string {
  const from = (state as { from?: unknown } | null)?.from
  return typeof from === 'string' && from.startsWith('/') && !from.startsWith('//') && !from.startsWith('/login') && !from.startsWith('/signup') ? from : '/'
}
