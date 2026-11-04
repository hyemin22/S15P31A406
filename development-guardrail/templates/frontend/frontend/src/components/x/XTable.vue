<script setup lang="ts">
// 사내 x-real-grid와 같은 모양의 간단한 표. 진짜 <table>로 그리고 편집 기능은 두지 않습니다.
import { computed } from 'vue'
import XIcon from './XIcon.vue'
import XSkeleton from './XSkeleton.vue'
import XTooltipButton from './XTooltipButton.vue'
import {
  compareTableValues,
  type XTableColumn,
  type XTableRow,
  type XTableRowKey,
  type XTableSort,
} from './table'

const props = withDefaults(
  defineProps<{
    columns: XTableColumn[]
    rows: readonly XTableRow[]
    /** 행을 구분할 키 이름 또는 함수. 체크 선택 값으로도 씁니다. */
    rowKey?: string | ((row: XTableRow, index: number) => XTableRowKey)
    /** 첫 열 체크박스(v-model:checked) */
    checkbox?: boolean
    /** No 열 */
    numbered?: boolean
    /** 이 저장소 추가: No 열 시작 번호 보정(페이지 이동 시 (page - 1) * size) */
    numberOffset?: number
    /** 불러오는 중이면 자리 표시 행 5개 */
    loading?: boolean
    emptyText?: string
    /** 이 저장소 추가: 빈 목록 행을 그리지 않습니다(오류 문구를 따로 보일 때). */
    hideEmpty?: boolean
    /** 행 클릭(@row-click) */
    clickableRows?: boolean
    /** 이 저장소 추가: clickableRows일 때 행에 Tab 포커스·Enter를 줄지. 행 안에 링크가 따로 있으면 끕니다. */
    rowFocusable?: boolean
    /** 화면 읽기 프로그램용 표 제목 */
    caption?: string
    /** 이 저장소 추가: 정렬 상태만 알리고 행 순서는 부모(서버)가 정합니다. */
    manualSort?: boolean
    /** 헤더를 위에 고정합니다. maxHeight와 함께 씁니다. */
    stickyHeader?: boolean
    /** 이 저장소 추가: 표 영역 최대 높이(CSS 길이). 넘치면 세로 스크롤 */
    maxHeight?: string
    /** 이 저장소 추가: 샘플 그리드처럼 칸을 세로선으로 나누고 머리글을 가운데 둡니다. */
    grid?: boolean
  }>(),
  {
    rowKey: 'id',
    checkbox: false,
    numbered: false,
    numberOffset: 0,
    loading: false,
    emptyText: '조회된 데이터가 없습니다.',
    hideEmpty: false,
    clickableRows: false,
    rowFocusable: true,
    caption: undefined,
    manualSort: false,
    stickyHeader: false,
    maxHeight: undefined,
    grid: false,
  },
)

const checked = defineModel<XTableRowKey[]>('checked', { default: () => [] })
const sort = defineModel<XTableSort | null>('sort', { default: null })

const emit = defineEmits<{
  'row-click': [row: XTableRow, index: number, event: MouseEvent | KeyboardEvent]
}>()

defineSlots<
  {
    [name: `cell-${string}`]: (props: { row: XTableRow; value: unknown; index: number }) => unknown
  } & {
    [name: `header-${string}`]: (props: { column: XTableColumn }) => unknown
  } & {
    /** 빈 목록 문구 */
    empty?: () => unknown
  }
>()

const LOADING_ROWS = 5

function valueOf(row: XTableRow, key: string): unknown {
  return (row as Record<string, unknown>)[key]
}

function keyOf(row: XTableRow, index: number): XTableRowKey {
  if (typeof props.rowKey === 'function') return props.rowKey(row, index)
  const value = valueOf(row, props.rowKey)
  return typeof value === 'string' || typeof value === 'number' ? value : index
}

const entries = computed(() => {
  const list = props.rows.map((row, index) => ({ row, key: keyOf(row, index) }))
  const current = sort.value
  if (!current || props.manualSort) return list
  const sign = current.direction === 'desc' ? -1 : 1
  return list.sort((a, b) => {
    const left = valueOf(a.row, current.key)
    const right = valueOf(b.row, current.key)
    const result = compareTableValues(left, right)
    // 빈 값은 방향과 관계없이 뒤에 둡니다.
    const empty = left == null || left === '' || right == null || right === ''
    return empty ? result : result * sign
  })
})

const columnCount = computed(
  () => props.columns.length + (props.checkbox ? 1 : 0) + (props.numbered ? 1 : 0),
)

// ── 머리글 줄: group이 있으면 위 줄에 묶음 칸, 아래 줄에 묶인 열을 둡니다. ──
interface HeaderCell {
  key: string
  /** 묶음 칸이면 없습니다. */
  column?: XTableColumn
  group?: string
  colspan?: number
  rowspan?: number
}

const headerRows = computed<HeaderCell[][]>(() => {
  if (!props.columns.some((column) => column.group))
    return [props.columns.map((column) => ({ key: column.key, column }))]
  const top: HeaderCell[] = []
  const bottom: HeaderCell[] = []
  for (const column of props.columns) {
    if (!column.group) {
      top.push({ key: column.key, column, rowspan: 2 })
      continue
    }
    const last = top[top.length - 1]
    if (last && !last.column && last.group === column.group) last.colspan = (last.colspan ?? 1) + 1
    else top.push({ key: `group-${column.key}`, group: column.group, colspan: 1 })
    bottom.push({ key: column.key, column })
  }
  return [top, bottom]
})

// ── 체크 선택 ──
const checkedSet = computed(() => new Set(checked.value))
const allChecked = computed(
  () => entries.value.length > 0 && entries.value.every((entry) => checkedSet.value.has(entry.key)),
)
const someChecked = computed(
  () => !allChecked.value && entries.value.some((entry) => checkedSet.value.has(entry.key)),
)

function toggleAll() {
  const visible = new Set(entries.value.map((entry) => entry.key))
  if (allChecked.value) checked.value = checked.value.filter((key) => !visible.has(key))
  else
    checked.value = [...checked.value, ...[...visible].filter((key) => !checkedSet.value.has(key))]
}

function toggleRow(key: XTableRowKey) {
  checked.value = checkedSet.value.has(key)
    ? checked.value.filter((item) => item !== key)
    : [...checked.value, key]
}

// ── 정렬: 없음 → 오름차순 → 내림차순 → 없음 ──
function toggleSort(column: XTableColumn) {
  const current = sort.value
  if (!current || current.key !== column.key) sort.value = { key: column.key, direction: 'asc' }
  else if (current.direction === 'asc') sort.value = { key: column.key, direction: 'desc' }
  else sort.value = null
}

function ariaSort(column: XTableColumn) {
  if (!column.sortable || sort.value?.key !== column.key) return undefined
  return sort.value.direction === 'asc' ? 'ascending' : 'descending'
}

function sortIcon(column: XTableColumn) {
  if (sort.value?.key !== column.key) return 'chevron-selector-vertical'
  return sort.value.direction === 'asc' ? 'arrow-up' : 'arrow-down'
}

// ── 행 클릭: 행 안의 버튼·링크·입력을 누른 것은 행 클릭으로 보지 않습니다. ──
const INTERACTIVE =
  'a, button, input, select, textarea, label, [role="button"], [role="checkbox"], [role="menuitem"]'

function onRowClick(row: XTableRow, index: number, event: MouseEvent) {
  if (!props.clickableRows) return
  const target = event.target as Element | null
  const interactive = target?.closest(INTERACTIVE)
  if (interactive && (event.currentTarget as Element).contains(interactive)) return
  emit('row-click', row, index, event)
}

function onRowKeydown(row: XTableRow, index: number, event: KeyboardEvent) {
  if (!props.clickableRows || event.target !== event.currentTarget) return
  event.preventDefault()
  emit('row-click', row, index, event)
}

function cellClass(column: XTableColumn) {
  return [`x-table__cell--${column.align ?? 'left'}`, { 'x-table__cell--nowrap': column.nowrap }]
}
</script>

<template>
  <div
    class="x-table"
    :class="{
      'x-table--sticky': stickyHeader,
      'x-table--scroll-y': maxHeight,
      'x-table--grid': grid,
    }"
    :style="{ maxHeight }"
  >
    <table class="x-table__table" :aria-busy="loading || undefined">
      <caption v-if="caption" class="sr-only">
        {{
          caption
        }}
      </caption>
      <colgroup>
        <col v-if="checkbox" class="x-table__col-check" />
        <col v-if="numbered" class="x-table__col-number" />
        <col v-for="column in columns" :key="column.key" :style="{ width: column.width }" />
      </colgroup>
      <thead>
        <tr v-for="(cells, rowIndex) in headerRows" :key="rowIndex">
          <template v-if="rowIndex === 0">
            <th v-if="checkbox" scope="col" class="x-table__check" :rowspan="headerRows.length">
              <input
                type="checkbox"
                class="x-table__checkbox"
                aria-label="전체 선택"
                :checked="allChecked"
                :indeterminate="someChecked"
                :disabled="loading || entries.length === 0"
                @change="toggleAll"
              />
            </th>
            <th
              v-if="numbered"
              scope="col"
              class="x-table__cell--center"
              :rowspan="headerRows.length"
            >
              No
            </th>
          </template>
          <template v-for="cell in cells" :key="cell.key">
            <th
              v-if="!cell.column"
              scope="colgroup"
              class="x-table__cell--center"
              :colspan="cell.colspan"
            >
              {{ cell.group }}
            </th>
            <th
              v-else
              scope="col"
              :class="cellClass(cell.column)"
              :rowspan="cell.rowspan"
              :aria-sort="ariaSort(cell.column)"
            >
              <span class="x-table__head">
                <span v-if="cell.column.required" class="x-table__required" aria-hidden="true"
                  >*</span
                >
                <button
                  v-if="cell.column.sortable"
                  type="button"
                  class="x-table__sort"
                  @click="toggleSort(cell.column)"
                >
                  <slot :name="`header-${cell.column.key}`" :column="cell.column">{{
                    cell.column.label
                  }}</slot>
                  <XIcon :icon="sortIcon(cell.column)" size="xs" />
                </button>
                <slot v-else :name="`header-${cell.column.key}`" :column="cell.column">{{
                  cell.column.label
                }}</slot>
                <span v-if="cell.column.required" class="sr-only">(필수)</span>
                <XTooltipButton
                  v-if="cell.column.info"
                  :text="cell.column.info"
                  icon="info-circle"
                  size="xsmall"
                  :label="`${cell.column.label} 설명`"
                />
              </span>
            </th>
          </template>
        </tr>
      </thead>
      <tbody v-if="loading">
        <tr v-for="index in LOADING_ROWS" :key="`loading-${index}`" class="x-table__row">
          <td v-for="cell in columnCount" :key="cell">
            <XSkeleton height="14px" />
          </td>
        </tr>
      </tbody>
      <tbody v-else-if="entries.length === 0 && !hideEmpty">
        <tr>
          <td :colspan="columnCount" class="x-table__empty-cell">
            <span class="x-table__empty">
              <XIcon icon="info-circle_solid" size="sm-md" class="x-table__empty-icon" />
              <slot name="empty">{{ emptyText }}</slot>
            </span>
          </td>
        </tr>
      </tbody>
      <tbody v-else>
        <tr
          v-for="(entry, index) in entries"
          :key="entry.key"
          class="x-table__row"
          :class="{
            'x-table__row--clickable': clickableRows,
            'x-table__row--checked': checkbox && checkedSet.has(entry.key),
          }"
          :tabindex="clickableRows && rowFocusable ? 0 : undefined"
          @click="onRowClick(entry.row, index, $event)"
          @keydown.enter="rowFocusable && onRowKeydown(entry.row, index, $event)"
        >
          <td v-if="checkbox" class="x-table__check">
            <input
              type="checkbox"
              class="x-table__checkbox"
              :aria-label="`${numberOffset + index + 1}번째 행 선택`"
              :checked="checkedSet.has(entry.key)"
              @change="toggleRow(entry.key)"
            />
          </td>
          <td v-if="numbered" class="x-table__cell--center x-table__number">
            {{ numberOffset + index + 1 }}
          </td>
          <td v-for="column in columns" :key="column.key" :class="cellClass(column)">
            <slot
              :name="`cell-${column.key}`"
              :row="entry.row"
              :value="valueOf(entry.row, column.key)"
              :index="index"
            >
              {{ valueOf(entry.row, column.key) ?? '' }}
            </slot>
          </td>
        </tr>
      </tbody>
    </table>
  </div>
</template>

<style>
/* 이 저장소 추가: position: relative로 칸 안의 절대 위치 요소(머리글의 .sr-only 등)가 표의 가로 스크롤 안에 머물게 합니다.
   없으면 그 요소가 표 밖 페이지 기준으로 놓여 좁은 화면에서 페이지 전체에 가로 스크롤이 생깁니다. */
.x-table {
  position: relative;
  width: 100%;
  min-width: 0;
  overflow-x: auto;
  background: var(--x-color-bg-base);
}
.x-table--scroll-y {
  overflow-y: auto;
}
.x-table__table {
  width: 100%;
  border-collapse: separate;
  border-spacing: 0;
  color: var(--x-color-fg-base);
  font-size: 13px;
  line-height: 20px;
}
.x-table__col-check {
  width: var(--x-size-base-lg);
}
.x-table__col-number {
  width: var(--x-size-base-2xl);
}
.x-table__table th {
  height: calc(var(--x-size-base-md) + var(--x-spacing-2xs) + var(--x-border-width-lg));
  padding: var(--x-spacing-xs) var(--x-spacing-md);
  border-top: var(--x-border-width-lg) solid var(--x-color-border-primary);
  border-bottom: var(--x-border-width-md) solid var(--x-color-border-base);
  background: var(--x-color-bg-secondary);
  color: var(--x-color-fg-secondary);
  font-size: 13px;
  font-weight: 600;
  text-align: left;
  white-space: nowrap;
  vertical-align: middle;
}
/* 묶음 머리글의 아래 줄은 위쪽 primary 선을 두지 않습니다. */
.x-table__table thead tr + tr th {
  border-top: 0;
}
.x-table--sticky .x-table__table thead th {
  position: sticky;
  top: 0;
  z-index: 1;
}
.x-table__table td {
  height: 35px;
  padding: var(--x-spacing-xs) var(--x-spacing-md);
  border-bottom: var(--x-border-width-md) solid var(--x-color-border-base);
  vertical-align: middle;
  /* 한글도 띄어쓰기에서만 줄을 바꾸고, 칸보다 긴 낱말(긴 ID 등)만 그 안에서 끊습니다. 칸을 글자 단위로 줄이지 않으므로
     좁은 화면에서는 표가 가로로 스크롤됩니다(.x-table의 overflow-x). */
  word-break: keep-all;
  overflow-wrap: break-word;
}
.x-table__head {
  display: inline-flex;
  align-items: center;
  gap: var(--x-spacing-2xs);
  max-width: 100%;
}
.x-table__required {
  color: var(--x-color-fg-error);
}
.x-table__sort {
  display: inline-flex;
  align-items: center;
  gap: var(--x-spacing-2xs);
  padding: 0;
  border: 0;
  border-radius: var(--x-radius-xs);
  background: none;
  color: inherit;
  font: inherit;
  cursor: pointer;
}
.x-table__sort:hover {
  color: var(--x-color-fg-base);
}
.x-table__sort:focus-visible {
  outline: none;
  box-shadow: 0 0 0 3px var(--x-color-effect-focus-primary);
}
th[aria-sort] .x-table__sort {
  color: var(--x-color-fg-primary);
}
/* 머리글(th 기본 왼쪽 정렬)도 열의 align을 따르게 .x-table__table을 붙여 우선합니다. */
.x-table__table .x-table__cell--left {
  text-align: left;
}
.x-table__table .x-table__cell--center {
  text-align: center;
}
.x-table__table .x-table__cell--right {
  text-align: right;
  font-variant-numeric: tabular-nums;
}
/* grid: 샘플 그리드처럼 칸을 세로선으로 나누고 머리글은 열 정렬과 관계없이 가운데 둡니다. */
.x-table--grid .x-table__table th,
.x-table--grid .x-table__table td {
  border-right: var(--x-border-width-md) solid var(--x-color-border-base);
}
/* 묶음 머리글의 아래 줄 첫 칸은 표 왼쪽 끝이 아니므로 첫 줄과 본문의 첫 칸에만 왼쪽 선을 둡니다. */
.x-table--grid .x-table__table thead tr:first-child th:first-child,
.x-table--grid .x-table__table td:first-child {
  border-left: var(--x-border-width-md) solid var(--x-color-border-base);
}
.x-table--grid .x-table__table th {
  text-align: center;
}
.x-table__table td.x-table__cell--nowrap,
.x-table__table th.x-table__cell--nowrap {
  white-space: nowrap;
  overflow-wrap: normal;
}
.x-table__table .x-table__check {
  padding: 0;
  text-align: center;
}
.x-table__checkbox {
  width: var(--x-size-base-xs);
  height: var(--x-size-base-xs);
  margin: 0;
  vertical-align: middle;
  accent-color: var(--x-color-bg-primary);
  cursor: pointer;
}
.x-table__checkbox:disabled {
  cursor: not-allowed;
}
.x-table__number {
  color: var(--x-color-fg-secondary);
  font-variant-numeric: tabular-nums;
}
.x-table__row:hover > td {
  background: var(--x-color-bg-hover);
}
.x-table__row--checked > td {
  background: var(--x-color-bg-selected);
}
.x-table__row--clickable {
  cursor: pointer;
}
.x-table__row--clickable:focus-visible {
  outline: none;
}
.x-table__row--clickable:focus-visible > td {
  background: var(--x-color-bg-selected);
  box-shadow: inset 0 0 0 1px var(--x-color-border-primary);
}
.x-table__table td.x-table__empty-cell {
  height: auto;
  padding: var(--x-spacing-4xl) var(--x-spacing-md);
  text-align: center;
}
.x-table__empty {
  display: inline-flex;
  align-items: center;
  gap: var(--x-spacing-xs);
  color: var(--x-color-fg-secondary);
}
.x-table__empty-icon {
  color: var(--x-color-badge-info-fg);
}
</style>
