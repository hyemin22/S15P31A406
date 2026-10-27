/** ISO 8601 일시에서 'MM.DD'를 꺼낸다. 시간대 변환 없이 서버가 준 날짜(+09:00)를 그대로 쓴다. */
export function formatMonthDay(isoDateTime: string): string {
  const [, month, day] = isoDateTime.slice(0, 10).split('-')
  return `${month}.${day}`
}

/** ISO 8601 일시에서 'YYYY.MM.DD'를 꺼낸다. 시간대 변환 없이 서버가 준 날짜(+09:00)를 그대로 쓴다. */
export function formatDate(isoDateTime: string): string {
  return isoDateTime.slice(0, 10).replace(/-/g, '.')
}

/** ISO 8601 일시에서 'HH:mm'을 꺼낸다. */
export function formatHourMinute(isoDateTime: string): string {
  return isoDateTime.slice(11, 16)
}

/** ISO 8601 일시에서 'MM.DD HH:mm'을 만든다. */
export function formatDateTime(isoDateTime: string): string {
  return `${formatMonthDay(isoDateTime)} ${formatHourMinute(isoDateTime)}`
}

const DAY_MS = 24 * 60 * 60 * 1000

/** 그 일시부터 지금까지 꽉 찬 날 수. 하루가 안 됐으면 0 */
export function daysSince(isoDateTime: string, now: Date = new Date()): number {
  const elapsed = now.getTime() - new Date(isoDateTime).getTime()
  return Math.max(0, Math.floor(elapsed / DAY_MS))
}
