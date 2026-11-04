// x-table: 빈 목록, 체크 선택, 셀 슬롯, 행 클릭, 정렬, 가로 스크롤 상자
import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { describe, expect, it } from 'vitest'
import { h } from 'vue'
import { mount } from '@vue/test-utils'
import XTable from '../XTable.vue'
import type { XTableColumn } from '../table'

interface Row {
  id: number
  name: string
  count: number | null
}

const columns: XTableColumn[] = [
  { key: 'name', label: '이름', sortable: true },
  { key: 'count', label: '건수', align: 'right', sortable: true, required: true },
]

const rows: Row[] = [
  { id: 1, name: '나', count: 3 },
  { id: 2, name: '가', count: 10 },
  { id: 3, name: '다', count: null },
]

function bodyTexts(wrapper: ReturnType<typeof mount>, column: number) {
  return wrapper.findAll('tbody tr').map((tr) => tr.findAll('td')[column]!.text())
}

describe('XTable', () => {
  it('빈 목록이면 기본 문구와 안내 아이콘을 가운데 보인다', () => {
    const wrapper = mount(XTable, { props: { columns, rows: [] } })
    const cell = wrapper.get('.x-table__empty-cell')
    expect(cell.text()).toBe('조회된 데이터가 없습니다.')
    expect(cell.attributes('colspan')).toBe('2')
    expect(cell.find('[data-icon="info-circle_solid"]').exists()).toBe(true)
  })

  it('진짜 table 요소와 sr-only caption, 필수 표시를 그린다', () => {
    const wrapper = mount(XTable, { props: { columns, rows, caption: '앱 목록' } })
    expect(wrapper.find('table').exists()).toBe(true)
    expect(wrapper.get('caption').text()).toBe('앱 목록')
    expect(wrapper.get('caption').classes()).toContain('sr-only')
    expect(wrapper.findAll('th')[1]!.find('.x-table__required').text()).toBe('*')
  })

  it('불러오는 중이면 자리 표시 행 5개를 보인다', () => {
    const wrapper = mount(XTable, { props: { columns, rows, loading: true } })
    expect(wrapper.findAll('tbody tr')).toHaveLength(5)
    expect(wrapper.findAll('.x-skeleton').length).toBe(10)
    expect(wrapper.get('table').attributes('aria-busy')).toBe('true')
  })

  it('체크박스로 행과 전체를 선택한다', async () => {
    const wrapper = mount(XTable, {
      props: {
        columns,
        rows,
        checkbox: true,
        checked: [] as (string | number)[],
        'onUpdate:checked': (value: (string | number)[]) => wrapper.setProps({ checked: value }),
      },
    })
    const boxes = () => wrapper.findAll<HTMLInputElement>('tbody input[type="checkbox"]')
    await boxes()[1]!.setValue(true)
    expect(wrapper.props('checked')).toEqual([2])
    const all = wrapper.get<HTMLInputElement>('thead input[type="checkbox"]')
    expect(all.element.indeterminate).toBe(true)
    expect(all.attributes('aria-label')).toBe('전체 선택')

    await all.setValue(true)
    expect(wrapper.props('checked')).toEqual([2, 1, 3])
    expect(all.element.checked).toBe(true)

    await all.setValue(false)
    expect(wrapper.props('checked')).toEqual([])
  })

  it('#cell-{key} 슬롯으로 셀을 바꾸고 No 열을 그린다', () => {
    const wrapper = mount(XTable, {
      props: { columns, rows, numbered: true, numberOffset: 10 },
      slots: {
        'cell-name': ({ row, value, index }: { row: object; value: unknown; index: number }) =>
          h('strong', `${index}:${String(value)}:${(row as Row).id}`),
      },
    })
    expect(wrapper.findAll('tbody strong').map((node) => node.text())).toEqual([
      '0:나:1',
      '1:가:2',
      '2:다:3',
    ])
    expect(bodyTexts(wrapper, 0)).toEqual(['11', '12', '13'])
  })

  it('clickable-rows면 행 클릭을 알리되 안의 버튼 클릭은 무시한다', async () => {
    const wrapper = mount(XTable, {
      props: { columns, rows, clickableRows: true },
      slots: { 'cell-name': () => h('button', { type: 'button', class: 'inner' }, '열기') },
    })
    await wrapper.findAll('tbody td')[1]!.trigger('click')
    expect(wrapper.emitted('row-click')).toHaveLength(1)
    expect(wrapper.emitted('row-click')![0]![0]).toEqual(rows[0])
    expect(wrapper.emitted('row-click')![0]![1]).toBe(0)

    await wrapper.find('.inner').trigger('click')
    expect(wrapper.emitted('row-click')).toHaveLength(1)

    await wrapper.findAll('tbody tr')[2]!.trigger('keydown', { key: 'Enter' })
    expect(wrapper.emitted('row-click')).toHaveLength(2)
    expect(wrapper.findAll('tbody tr')[0]!.attributes('tabindex')).toBe('0')
  })

  it('헤더 정렬 버튼으로 오름·내림·해제를 돌고 행을 정렬한다', async () => {
    const wrapper = mount(XTable, {
      props: {
        columns,
        rows,
        sort: null,
        'onUpdate:sort': (value: unknown) => wrapper.setProps({ sort: value as never }),
      },
    })
    const sortButton = () => wrapper.findAll('th')[1]!.get('button')

    await sortButton().trigger('click')
    expect(wrapper.props('sort')).toEqual({ key: 'count', direction: 'asc' })
    expect(wrapper.findAll('th')[1]!.attributes('aria-sort')).toBe('ascending')
    expect(bodyTexts(wrapper, 1)).toEqual(['3', '10', ''])

    await sortButton().trigger('click')
    expect(wrapper.props('sort')).toEqual({ key: 'count', direction: 'desc' })
    expect(bodyTexts(wrapper, 1)).toEqual(['10', '3', ''])

    await sortButton().trigger('click')
    expect(wrapper.props('sort')).toBeNull()
    expect(wrapper.findAll('th')[1]!.attributes('aria-sort')).toBeUndefined()
    expect(bodyTexts(wrapper, 0)).toEqual(['나', '가', '다'])

    await wrapper.setProps({ sort: { key: 'name', direction: 'asc' } })
    expect(bodyTexts(wrapper, 0)).toEqual(['가', '나', '다'])
  })

  it('manual-sort면 정렬 상태만 알리고 행 순서는 그대로 둔다', async () => {
    const wrapper = mount(XTable, {
      props: { columns, rows, manualSort: true, sort: { key: 'name', direction: 'asc' } },
    })
    expect(bodyTexts(wrapper, 0)).toEqual(['나', '가', '다'])
  })

  it('group이 같은 이웃 열은 머리글 위 칸 하나로 묶고, 묶지 않은 열은 두 줄을 차지한다', () => {
    const wrapper = mount(XTable, {
      props: {
        columns: [
          { key: 'name', label: '이름' },
          { key: 'dev', label: 'DEV', group: '환경' },
          { key: 'prod', label: 'PROD', group: '환경' },
        ],
        rows: [{ id: 1, name: '가', dev: '정상', prod: '장애' }],
        checkbox: true,
      },
    })
    const [top, bottom] = wrapper.findAll('thead tr')
    const topCells = top!.findAll('th')
    expect(topCells.map((th) => th.text())).toEqual(['', '이름', '환경'])
    expect(topCells[0]!.attributes('rowspan')).toBe('2')
    expect(topCells[1]!.attributes('rowspan')).toBe('2')
    expect(topCells[2]!.attributes()).toMatchObject({ colspan: '2', scope: 'colgroup' })
    expect(bottom!.findAll('th').map((th) => th.text())).toEqual(['DEV', 'PROD'])
    expect(wrapper.findAll('tbody td').map((td) => td.text())).toEqual(['', '가', '정상', '장애'])
  })

  it('grid면 샘플 그리드 모양 클래스를 붙인다', () => {
    expect(mount(XTable, { props: { columns, rows } }).classes()).not.toContain('x-table--grid')
    expect(mount(XTable, { props: { columns, rows, grid: true } }).classes()).toContain(
      'x-table--grid',
    )
  })

  it('칸 안의 절대 위치 글자(.sr-only)가 표 밖 페이지를 넓히지 않게 표 상자를 기준으로 둔다', () => {
    // jsdom은 레이아웃을 계산하지 않으므로 스타일 원본으로 확인합니다. 화면 측정은 MR의 측정 표로 대신합니다.
    const source = readFileSync(join(import.meta.dirname, '../XTable.vue'), 'utf8')
    const rule = source.match(/\n\.x-table \{([^}]*)\}/)?.[1] ?? ''
    expect(rule).toMatch(/position: relative;/)
    expect(rule).toMatch(/overflow-x: auto;/)
  })
})
