export const lobbyPath = '/practice/lobby'
export const queuePath = (sessionId: string | number) => `/practice/queue/${sessionId}`
// 좌석 선택 화면이 연습 사이트로 옮겨 오면 이 경로만 바꾼다
export const seatPath = (sessionId: string | number) => `/sessions/${sessionId}/seats`
