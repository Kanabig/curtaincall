export const lobbyPath = '/practice/lobby'
export const queuePath = (sessionId: string | number) => `/practice/queue/${sessionId}`
export const seatPath = (sessionId: string | number) => `/practice/sessions/${sessionId}/seats`
export const resultPath = '/practice/result'
