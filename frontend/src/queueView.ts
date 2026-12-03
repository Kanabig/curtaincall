/** 대기 진행률(0~1). 처음 본 내 앞 인원 대비 줄어든 비율. 처음 값이 0이면 곧 입장이므로 1. */
export function queueProgress(initialAhead: number, ahead: number): number {
  if (initialAhead <= 0) return 1
  return Math.min(1, Math.max(0, 1 - ahead / initialAhead))
}

/** 예상 입장 문구 */
export function etaLabel(seconds: number): string {
  if (seconds < 60) return `${Math.max(1, Math.ceil(seconds))}초 안에`
  return `약 ${Math.ceil(seconds / 60)}분 뒤`
}
