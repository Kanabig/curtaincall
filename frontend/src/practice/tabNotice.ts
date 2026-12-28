export const ADMITTED_TITLE = '★ 입장했어요! 좌석을 골라 주세요'

let restore: (() => void) | undefined

/**
 * 숨은 탭에서 입장하면 탭 제목으로 알리고, 탭으로 돌아오면 원래대로 돌린다.
 * 입장 직후 좌석 화면으로 넘어가므로 대기열 화면이 내려간 뒤에도 남아야 한다
 */
export function notifyAdmitted() {
  if (restore || !document.hidden) return
  const original = document.title
  const onChange = () => {
    if (!document.hidden) restore?.()
  }
  restore = () => {
    document.title = original
    document.removeEventListener('visibilitychange', onChange)
    restore = undefined
  }
  document.title = ADMITTED_TITLE
  document.addEventListener('visibilitychange', onChange)
}
