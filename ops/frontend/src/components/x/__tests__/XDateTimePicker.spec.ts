// x-date-time-picker: value-format 변환, min·max, 오늘·지우기, date-type, readonly
import { afterEach, describe, expect, it, vi } from 'vitest'
import { mount, type VueWrapper } from '@vue/test-utils'
import XDateTimePicker from '../XDateTimePicker.vue'

function withModel(props: Record<string, unknown>) {
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  const wrapper: VueWrapper<any> = mount(XDateTimePicker, {
    props: {
      ...props,
      'onUpdate:modelValue': (value: unknown) => wrapper.setProps({ modelValue: value }),
    },
  })
  return wrapper
}

afterEach(() => {
  vi.useRealTimers()
})

describe('XDateTimePicker', () => {
  it('YYYYMMDD 모델을 날짜 입력값으로 보이고, 고른 날짜를 다시 YYYYMMDD로 넣는다', async () => {
    const wrapper = withModel({ modelValue: '20261029', min: '20261001', max: '20261231' })
    const input = wrapper.get('input')
    expect(input.attributes('type')).toBe('date')
    expect((input.element as HTMLInputElement).value).toBe('2026-10-29')
    expect(input.attributes('min')).toBe('2026-10-01')
    expect(input.attributes('max')).toBe('2026-12-31')
    await input.setValue('2026-11-03')
    expect(wrapper.props('modelValue')).toBe('20261103')
  })

  it('value-format과 datetime 형식을 지원한다', async () => {
    const wrapper = withModel({
      modelValue: '2026-10-29 09:30',
      type: 'datetime',
      valueFormat: 'YYYY-MM-DD HH:mm',
    })
    const input = wrapper.get('input')
    expect(input.attributes('type')).toBe('datetime-local')
    expect((input.element as HTMLInputElement).value).toBe('2026-10-29T09:30')
    await input.setValue('2026-10-30T18:05')
    expect(wrapper.props('modelValue')).toBe('2026-10-30 18:05')
  })

  it('today 버튼은 오늘, clearable 버튼은 빈 값을 넣는다', async () => {
    vi.useFakeTimers({ toFake: ['Date'] })
    vi.setSystemTime(new Date(2026, 9, 29, 14, 0))
    const wrapper = withModel({ modelValue: '', today: true, clearable: true })
    await wrapper.get('.x-date-time-picker__today').trigger('click')
    expect(wrapper.props('modelValue')).toBe('20261029')
    await wrapper.get('button[aria-label="지우기"]').trigger('click')
    expect(wrapper.props('modelValue')).toBe('')
  })

  it('date-type="date"면 Date 객체를 넣는다', async () => {
    const wrapper = withModel({ modelValue: null, dateType: 'date' })
    await wrapper.get('input').setValue('2026-01-02')
    const value = wrapper.props('modelValue') as Date
    expect(value).toBeInstanceOf(Date)
    expect([value.getFullYear(), value.getMonth(), value.getDate()]).toEqual([2026, 0, 2])
  })

  it('readonly면 입력을 막고 오늘·지우기 버튼을 숨긴다', () => {
    const wrapper = mount(XDateTimePicker, {
      props: { modelValue: '20261029', readonly: true, today: true, clearable: true },
    })
    expect(wrapper.get('input').attributes('readonly')).toBeDefined()
    expect(wrapper.find('.x-date-time-picker__today').exists()).toBe(false)
    expect(wrapper.find('button[aria-label="지우기"]').exists()).toBe(false)
  })
})
