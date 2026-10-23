/** 숫자를 천 단위 구분 기호와 함께 보여 준다. 예: 1356 → '1,356' */
export function formatNumber(value: number): string {
  return value.toLocaleString('ko-KR')
}

/** ISO 8601 일시나 날짜에서 'YYYY.MM.DD'를 꺼낸다. */
export function formatDate(isoDateTime: string): string {
  return isoDateTime.slice(0, 10).split('-').join('.')
}

/** ISO 8601 일시에서 'MM.DD'를 꺼낸다. 시간대 변환 없이 서버가 준 날짜(+09:00)를 그대로 쓴다. */
export function formatMonthDay(isoDateTime: string): string {
  const [, month, day] = isoDateTime.slice(0, 10).split('-')
  return `${month}.${day}`
}

/** ISO 8601 일시에서 'HH:mm'을 꺼낸다. */
export function formatHourMinute(isoDateTime: string): string {
  return isoDateTime.slice(11, 16)
}

/** ISO 8601 일시에서 'MM.DD HH:mm'을 꺼낸다. */
export function formatMonthDayTime(isoDateTime: string): string {
  return `${formatMonthDay(isoDateTime)} ${formatHourMinute(isoDateTime)}`
}

/** ISO 8601 일시에서 'HH:mm:ss'를 꺼낸다. */
export function formatTime(isoDateTime: string): string {
  return isoDateTime.slice(11, 19)
}
