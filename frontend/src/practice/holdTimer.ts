/** 점유 시간이 거의 끝났는지. 라운드 점유 시간(holdSeconds)의 20% 이하 */
export const isUrgent = (left: number, holdSeconds: number) => holdSeconds > 0 && left <= holdSeconds * 0.2
