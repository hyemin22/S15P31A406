import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import SelectionForm from '../planning-selector/SelectionForm.vue'
import SelectionApp from '../planning-selector/SelectionApp.vue'
import type { SelectionQuestion } from '../planning-selector/types'

const options = [
  { value: 'trend', label: '월별 추이', description: '추이 그래프' },
  { value: 'departments', label: '부서 비교', description: '비교 그래프' },
  { value: 'kpi', label: '핵심 수치', description: '요약 카드' },
  { value: 'none', label: '보기만', description: '입력하지 않음' },
]
function question(overrides: Partial<SelectionQuestion> = {}): SelectionQuestion {
  return {
    title: '어떤 화면이 필요할까요?',
    explain: '필요한 기능을 골라 주세요.',
    multiSelect: true,
    options,
    exclusive: ['none'],
    selected: [],
    custom: '',
    allowCustom: true,
    ...overrides,
  }
}
let wrapper: VueWrapper | undefined
afterEach(() => {
  wrapper?.unmount()
  document.body.innerHTML = ''
  vi.unstubAllGlobals()
})
function form(q = question()) {
  // 네이티브 체크박스·라디오는 문서에 붙어 있어야 클릭으로 change가 납니다.
  wrapper = mount(SelectionForm, { props: { question: q }, attachTo: document.body })
  return wrapper
}
async function toggle(view: VueWrapper, label: string) {
  await view.get(`input[type="checkbox"][aria-label="${label}"]`).trigger('click')
}
/** 체크된 항목 수(x-checkbox·x-radio는 네이티브 input입니다) */
function checkedCount(view: VueWrapper, type: 'checkbox' | 'radio') {
  return view
    .findAll(`input[type="${type}"]`)
    .filter((input) => (input.element as HTMLInputElement).checked).length
}

describe('기획 선택 화면', () => {
  it('복수 선택은 한 화면에서 여러 체크를 유지하고 완료할 때 한 번 제출한다', async () => {
    const view = form(question({ selected: ['trend'] }))
    expect(view.findAll('input[type="checkbox"]')).toHaveLength(4)
    await toggle(view, '부서 비교')
    await toggle(view, '핵심 수치')
    expect(checkedCount(view, 'checkbox')).toBe(3)
    expect(view.emitted('submit')).toBeUndefined()
    await view.get('form').trigger('submit')
    expect(view.emitted('submit')).toEqual([
      [{ selected: ['trend', 'departments', 'kpi'], custom: '' }],
    ])
  })
  it('체크를 해제해도 나머지 선택은 유지한다', async () => {
    const view = form(question({ selected: ['trend', 'departments'] }))
    await toggle(view, '월별 추이')
    await view.get('form').trigger('submit')
    expect(view.emitted('submit')).toEqual([[{ selected: ['departments'], custom: '' }]])
  })
  it('단일 선택은 라디오로 표시하고 다른 항목을 고르면 이전 항목을 해제한다', async () => {
    const view = form(question({ multiSelect: false, selected: ['trend'] }))
    expect(view.findAll('input[type="checkbox"]')).toHaveLength(0)
    await view.get('input[type="radio"][aria-label="부서 비교"]').trigger('click')
    expect(checkedCount(view, 'radio')).toBe(1)
    await view.get('form').trigger('submit')
    expect(view.emitted('submit')).toEqual([[{ selected: ['departments'], custom: '' }]])
  })
  it('배타 항목과 일반 항목을 함께 확정하지 않는다', async () => {
    const view = form(question({ selected: ['trend', 'departments'] }))
    await toggle(view, '보기만')
    expect(checkedCount(view, 'checkbox')).toBe(1)
    await toggle(view, '핵심 수치')
    await view.get('form').trigger('submit')
    expect(view.emitted('submit')).toEqual([[{ selected: ['kpi'], custom: '' }]])
  })
  it('빈 선택은 완료를 막고 직접 입력은 원문을 보존한다', async () => {
    const view = form()
    expect(view.get('button[type="submit"]').attributes('disabled')).toBeDefined()
    await view.get('#custom-answer').setValue('<img src=x> 새 기능')
    expect(view.get('button[type="submit"]').attributes('disabled')).toBeUndefined()
    expect(view.find('img').exists()).toBe(false)
    await view.get('form').trigger('submit')
    expect(view.emitted('submit')).toEqual([[{ selected: [], custom: '<img src=x> 새 기능' }]])
  })
  it('완료 버튼 전에는 API에 답을 보내지 않고 여러 선택을 한 번에 저장한다', async () => {
    const fetchMock = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(new Response(JSON.stringify(question({ selected: ['trend'] }))))
      .mockResolvedValueOnce(new Response())
    vi.stubGlobal('fetch', fetchMock)
    wrapper = mount(SelectionApp, { attachTo: document.body })
    await flushPromises()
    await toggle(wrapper, '부서 비교')
    await toggle(wrapper, '핵심 수치')
    expect(fetchMock).toHaveBeenCalledTimes(1)
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    expect(fetchMock).toHaveBeenCalledTimes(2)
    expect(JSON.parse(String(fetchMock.mock.calls[1]![1]!.body))).toEqual({
      selected: ['trend', 'departments', 'kpi'],
      custom: '',
    })
    expect(wrapper.text()).toContain('선택을 저장했어요')
  })
  it('취소는 선택 제출과 구분한다', async () => {
    const view = form(question({ selected: ['trend'] }))
    await view
      .findAll('button')
      .find((b) => b.text() === '취소')!
      .trigger('click')
    expect(view.emitted('cancel')).toHaveLength(1)
    expect(view.emitted('submit')).toBeUndefined()
  })
})
