// x-table의 열 정의와 정렬 상태 타입입니다.

export interface XTableColumn {
  /** 행 객체에서 값을 꺼낼 키. #cell-{key}, #header-{key} 슬롯 이름에도 씁니다. */
  key: string
  label: string
  /** CSS 길이. 예: '120px', '20%' */
  width?: string
  align?: 'left' | 'center' | 'right'
  /** 헤더 앞 빨간 * */
  required?: boolean
  /** 헤더 옆 도움말 툴팁 */
  info?: string
  sortable?: boolean
  /** 줄바꿈하지 않습니다. */
  nowrap?: boolean
  /** 이 저장소 추가: group이 같은 이웃 열을 머리글 위 칸 하나로 묶습니다. 묶지 않은 열의 머리글은 두 줄을 차지합니다. */
  group?: string
}

export interface XTableSort {
  key: string
  direction: 'asc' | 'desc'
}

export type XTableRowKey = string | number

/**
 * 표의 행. 화면마다 행 모양이 달라 슬롯·이벤트에서 필드를 바로 읽도록 any로 둡니다.
 * (index.ts의 Record<string, Component>에 generic 컴포넌트를 넣을 수 없어 generic을 쓰지 않습니다.)
 */
// eslint-disable-next-line @typescript-eslint/no-explicit-any
export type XTableRow = any

/** 값 비교: 숫자는 크기, 나머지는 한국어 문자열 순서. 빈 값은 항상 뒤로 보냅니다. */
export function compareTableValues(a: unknown, b: unknown): number {
  const emptyA = a == null || a === ''
  const emptyB = b == null || b === ''
  if (emptyA || emptyB) return emptyA === emptyB ? 0 : emptyA ? 1 : -1
  if (typeof a === 'number' && typeof b === 'number') return a - b
  if (a instanceof Date && b instanceof Date) return a.getTime() - b.getTime()
  return String(a).localeCompare(String(b), 'ko', { numeric: true })
}
