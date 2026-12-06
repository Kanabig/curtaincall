export const lobbyPath = '/lobby'
export const queuePath = (sessionId: string | number) => `/queue/${sessionId}`
export const seatPath = (sessionId: string | number) => `/sessions/${sessionId}/seats`
export const resultPath = '/result'
