// 데이터 소스 화면은 인증된 관리자 상태에서 검증합니다.
vi.mock('@/auth/runtime', () => ({
  getSession: () => ({
    ensure: async () => {},
    getAccessToken: () => 'test-access-token',
    invalidate: vi.fn<() => void>(),
  }),
}))

import { afterEach, describe, expect, it, vi } from 'vitest'
import { DOMWrapper, flushPromises, mount } from '@vue/test-utils'

import type { DataSource } from '../api/dataSource'
import DataSourceAdminView from '../views/DataSourceAdminView.vue'

const SALES: DataSource = {
  dataSourceId: 1,
  target: 'ATHENA_TABLE',
  key: 'sales.daily_sales',
  permissions: ['READ'],
  displayName: '일별 판매 실적',
  description: '주유소별 일 판매량',
}

const BUCKET: DataSource = {
  dataSourceId: 2,
  target: 'OBJECT_STORAGE',
  key: 'gscode-report',
  permissions: ['CREATE', 'READ'],
  displayName: '보고서 파일',
  description: null,
}

const PRIVATE_APP_TABLE: DataSource = {
  dataSourceId: 3,
  target: 'SHARED_RDBMS',
  key: null,
  permissions: ['PRIVATE_APP_TABLE'],
  displayName: '앱 전용 테이블',
  description: null,
}

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

function errorResponse(status: number, code: string, message: string): Response {
  return jsonResponse(status, { error: { code, message } })
}

/** 응답을 차례로 돌려줍니다. 첫 응답은 데이터 소스 목록(DS-01)입니다. */
function fetchSequence(...responses: Response[]) {
  const mock = vi.fn<typeof fetch>()
  responses.forEach((response) => mock.mockResolvedValueOnce(response))
  return mock
}

async function mountView(fetchMock: ReturnType<typeof fetchSequence>) {
  vi.stubGlobal('fetch', fetchMock)
  const wrapper = mount(DataSourceAdminView, { attachTo: document.body })
  await flushPromises()
  return wrapper
}

/** 모달은 body로 옮겨져 그려지므로 document에서 찾습니다. */
function inBody(selector: string): DOMWrapper<HTMLElement> {
  const element = document.body.querySelector<HTMLElement>(selector)
  if (!element) {
    throw new Error(`${selector}가 없습니다.`)
  }
  return new DOMWrapper(element)
}

function buttonInBody(text: string): DOMWrapper<HTMLElement> {
  const button = [...document.body.querySelectorAll<HTMLElement>('button')].find(
    (element) => element.textContent?.trim() === text,
  )
  if (!button) {
    throw new Error(`${text} 버튼이 없습니다.`)
  }
  return new DOMWrapper(button)
}

afterEach(() => {
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
  document.body.innerHTML = ''
})

describe('DataSourceAdminView', () => {
  it('데이터 소스의 표시명·종류·테이블명·세부 권한을 보여 준다', async () => {
    const wrapper = await mountView(fetchSequence(jsonResponse(200, { data: [SALES, BUCKET] })))

    const rows = wrapper.findAll('tbody tr')
    expect(rows).toHaveLength(2)
    expect(rows[0]!.text()).toContain('일별 판매 실적')
    expect(rows[0]!.text()).toContain('주유소별 일 판매량')
    expect(rows[0]!.text()).toContain('Athena 테이블')
    expect(rows[0]!.text()).toContain('sales.daily_sales')
    expect(rows[0]!.text()).toContain('읽기')
    expect(rows[1]!.text()).toContain('오브젝트 스토리지')
    expect(rows[1]!.text()).toContain('생성')
  })

  it('테이블명 없는 앱 전용 테이블은 「앱 전용」으로 보여 준다', async () => {
    const wrapper = await mountView(
      fetchSequence(jsonResponse(200, { data: [PRIVATE_APP_TABLE, { ...BUCKET, key: null }] })),
    )

    const keyCells = wrapper.findAll('tbody tr').map((row) => row.findAll('td')[2]!.text())
    expect(keyCells).toEqual(['앱 전용', '-'])
  })

  it('공용 PostgreSQL에 앱 전용 테이블 권한만 고르면 테이블명을 비워 null로 보낸다', async () => {
    const fetchMock = fetchSequence(
      jsonResponse(200, { data: [] }),
      jsonResponse(201, { data: PRIVATE_APP_TABLE }),
      jsonResponse(200, { data: [PRIVATE_APP_TABLE] }),
    )
    const wrapper = await mountView(fetchMock)

    await wrapper
      .findAll('button')
      .find((b) => b.text() === '데이터 소스 등록')!
      .trigger('click')
    await flushPromises()
    await inBody('#data-source-target-SHARED_RDBMS').trigger('click')
    expect(inBody('label[for="data-source-key"]').text()).toBe('테이블명')

    // 기존 테이블을 읽는 권한이 섞이면 테이블명이 있어야 합니다.
    await inBody('#data-source-permission-READ').trigger('click')
    await inBody('#data-source-permission-PRIVATE_APP_TABLE').trigger('click')
    await inBody('#data-source-display-name').setValue('앱 전용 테이블')
    await buttonInBody('등록').trigger('click')
    await flushPromises()
    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(inBody('#data-source-key').attributes('aria-invalid')).toBe('true')

    await inBody('#data-source-permission-READ').trigger('click')
    expect(inBody('label[for="data-source-key"]').text()).toMatch(/^테이블명\s+선택$/)
    expect(inBody('#data-source-key-hint').text()).toContain('비워 둘 수 있습니다')
    await inBody('#data-source-key').setValue('  ')
    await buttonInBody('등록').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenNthCalledWith(
      2,
      '/api/v1/admin/data-sources',
      expect.objectContaining({
        method: 'POST',
        body: JSON.stringify({
          target: 'SHARED_RDBMS',
          key: null,
          permissions: ['PRIVATE_APP_TABLE'],
          displayName: '앱 전용 테이블',
          description: null,
        }),
      }),
    )
    expect(wrapper.findAll('tbody tr')[0]!.text()).toContain('앱 전용')
  })

  it('다른 종류는 앱 전용 테이블 권한만 골라도 테이블명·버킷이 있어야 한다', async () => {
    const fetchMock = fetchSequence(jsonResponse(200, { data: [] }))
    const wrapper = await mountView(fetchMock)

    await wrapper
      .findAll('button')
      .find((b) => b.text() === '데이터 소스 등록')!
      .trigger('click')
    await flushPromises()
    await inBody('#data-source-target-OBJECT_STORAGE').trigger('click')
    await inBody('#data-source-permission-PRIVATE_APP_TABLE').trigger('click')
    await inBody('#data-source-display-name').setValue('보고서 파일')
    expect(inBody('label[for="data-source-key"]').text()).toBe('버킷')
    expect(document.body.querySelector('#data-source-key-hint')).toBeNull()
    await buttonInBody('등록').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(inBody('#data-source-key').attributes('aria-invalid')).toBe('true')
  })

  it('테이블명 없는 앱 전용 테이블을 고치면 null로 보내고, 이미 있으면 서버의 안내를 보여 준다', async () => {
    const fetchMock = fetchSequence(
      jsonResponse(200, { data: [PRIVATE_APP_TABLE] }),
      errorResponse(
        409,
        'ERR-DS-04',
        '앱 전용 테이블 데이터 소스는 이미 있습니다. 기존 항목을 고쳐 쓰세요.',
      ),
    )
    const wrapper = await mountView(fetchMock)

    await wrapper.find('button[aria-label="앱 전용 테이블 수정"]').trigger('click')
    await flushPromises()
    expect((inBody('#data-source-key').element as HTMLInputElement).value).toBe('')
    await buttonInBody('저장').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenNthCalledWith(
      2,
      '/api/v1/admin/data-sources/3',
      expect.objectContaining({
        method: 'PUT',
        body: JSON.stringify({
          target: 'SHARED_RDBMS',
          key: null,
          permissions: ['PRIVATE_APP_TABLE'],
          displayName: '앱 전용 테이블',
          description: null,
        }),
      }),
    )
    expect(inBody('[role="alert"]').text()).toBe(
      '앱 전용 테이블 데이터 소스는 이미 있습니다. 기존 항목을 고쳐 쓰세요.',
    )
    expect(document.body.querySelector('#data-source-form')).not.toBeNull()
  })

  it('등록한 데이터 소스가 없으면 안내를 보여 준다', async () => {
    const wrapper = await mountView(fetchSequence(jsonResponse(200, { data: [] })))

    expect(wrapper.text()).toContain('등록한 데이터 소스가 없습니다.')
  })

  it('등록 모달에서 입력한 값으로 등록하고 목록을 다시 불러온다', async () => {
    const fetchMock = fetchSequence(
      jsonResponse(200, { data: [] }),
      jsonResponse(201, { data: BUCKET }),
      jsonResponse(200, { data: [BUCKET] }),
    )
    const wrapper = await mountView(fetchMock)

    await wrapper
      .findAll('button')
      .find((b) => b.text() === '데이터 소스 등록')!
      .trigger('click')
    await flushPromises()
    await inBody('#data-source-target-OBJECT_STORAGE').trigger('click')
    expect(document.body.textContent).toContain('버킷')
    await inBody('#data-source-key').setValue('  gscode-report ')
    await inBody('#data-source-permission-READ').trigger('click')
    await inBody('#data-source-permission-CREATE').trigger('click')
    await inBody('#data-source-display-name').setValue('보고서 파일')
    await buttonInBody('등록').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenNthCalledWith(
      2,
      '/api/v1/admin/data-sources',
      expect.objectContaining({
        method: 'POST',
        headers: expect.any(Headers),
        body: JSON.stringify({
          target: 'OBJECT_STORAGE',
          key: 'gscode-report',
          permissions: ['CREATE', 'READ'],
          displayName: '보고서 파일',
          description: null,
        }),
      }),
    )
    expect(fetchMock).toHaveBeenCalledTimes(3)
    expect(wrapper.findAll('tbody tr')[0]!.text()).toContain('보고서 파일')
    expect(document.body.querySelector('#data-source-form')).toBeNull()
  })

  it('필수 값이나 세부 권한이 비면 요청하지 않고 알려 준다', async () => {
    const fetchMock = fetchSequence(jsonResponse(200, { data: [] }))
    const wrapper = await mountView(fetchMock)

    await wrapper
      .findAll('button')
      .find((b) => b.text() === '데이터 소스 등록')!
      .trigger('click')
    await flushPromises()
    await buttonInBody('등록').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(inBody('[role="alert"]').text()).toBe('표시 항목을 모두 입력해 주세요.')
    expect(inBody('#data-source-key').attributes('aria-invalid')).toBe('true')

    await inBody('#data-source-key').setValue('sales.daily')
    await inBody('#data-source-display-name').setValue('판매')
    await buttonInBody('등록').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(inBody('[role="alert"]').text()).toBe('세부 권한을 하나 이상 골라 주세요.')
  })

  it('중복이면 서버의 오류 문구를 모달에 보여 주고 창을 닫지 않는다', async () => {
    const wrapper = await mountView(
      fetchSequence(
        jsonResponse(200, { data: [SALES] }),
        errorResponse(
          409,
          'ERR-DS-02',
          '같은 종류에 같은 테이블명·버킷의 데이터 소스가 이미 있습니다.',
        ),
      ),
    )

    await wrapper.find('button[aria-label="일별 판매 실적 수정"]').trigger('click')
    await flushPromises()
    await buttonInBody('저장').trigger('click')
    await flushPromises()

    expect(inBody('[role="alert"]').text()).toBe(
      '같은 종류에 같은 테이블명·버킷의 데이터 소스가 이미 있습니다.',
    )
    expect(document.body.querySelector('#data-source-form')).not.toBeNull()
  })

  it('수정 모달은 지금 값으로 채워지고, 고친 값으로 수정한다', async () => {
    const fetchMock = fetchSequence(
      jsonResponse(200, { data: [SALES] }),
      jsonResponse(200, { data: { ...SALES, displayName: '판매 실적' } }),
      jsonResponse(200, { data: [{ ...SALES, displayName: '판매 실적' }] }),
    )
    const wrapper = await mountView(fetchMock)

    await wrapper.find('button[aria-label="일별 판매 실적 수정"]').trigger('click')
    await flushPromises()
    expect((inBody('#data-source-key').element as HTMLInputElement).value).toBe('sales.daily_sales')
    expect(inBody('#data-source-permission-READ').attributes('aria-checked')).toBe('true')
    await inBody('#data-source-display-name').setValue('판매 실적')
    await buttonInBody('저장').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenNthCalledWith(
      2,
      '/api/v1/admin/data-sources/1',
      expect.objectContaining({
        method: 'PUT',
        headers: expect.any(Headers),
        body: JSON.stringify({
          target: 'ATHENA_TABLE',
          key: 'sales.daily_sales',
          permissions: ['READ'],
          displayName: '판매 실적',
          description: '주유소별 일 판매량',
        }),
      }),
    )
    expect(wrapper.findAll('tbody tr')[0]!.text()).toContain('판매 실적')
  })

  it('쓰고 있는 데이터 소스를 삭제하면 이유를 보여 주고 목록에 남긴다', async () => {
    const fetchMock = fetchSequence(
      jsonResponse(200, { data: [SALES] }),
      errorResponse(409, 'ERR-DS-03', '사용 중인 데이터 소스는 삭제할 수 없습니다.'),
    )
    const wrapper = await mountView(fetchMock)

    await wrapper.find('button[aria-label="일별 판매 실적 삭제"]').trigger('click')
    await flushPromises()
    expect(document.body.textContent).toContain('일별 판매 실적을(를) 삭제할까요?')
    await buttonInBody('삭제').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenNthCalledWith(
      2,
      '/api/v1/admin/data-sources/1',
      expect.objectContaining({
        method: 'DELETE',
      }),
    )
    expect(inBody('[role="alert"]').text()).toBe('사용 중인 데이터 소스는 삭제할 수 없습니다.')
    expect(wrapper.findAll('tbody tr')).toHaveLength(1)
  })

  it('쓰지 않는 데이터 소스를 삭제하면 목록을 다시 불러온다', async () => {
    const fetchMock = fetchSequence(
      jsonResponse(200, { data: [SALES] }),
      new Response(null, { status: 204 }),
      jsonResponse(200, { data: [] }),
    )
    const wrapper = await mountView(fetchMock)

    await wrapper.find('button[aria-label="일별 판매 실적 삭제"]').trigger('click')
    await flushPromises()
    await buttonInBody('삭제').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledTimes(3)
    expect(wrapper.text()).toContain('등록한 데이터 소스가 없습니다.')
  })

  it('관리자가 아니면 서버가 거부한 이유를 보여 준다', async () => {
    const wrapper = await mountView(
      fetchSequence(
        jsonResponse(200, { data: [SALES] }),
        errorResponse(403, 'ERR-COMMON-03', '요청한 자원에 대한 접근 권한이 없습니다.'),
      ),
    )

    await wrapper.find('button[aria-label="일별 판매 실적 삭제"]').trigger('click')
    await flushPromises()
    await buttonInBody('삭제').trigger('click')
    await flushPromises()

    expect(inBody('[role="alert"]').text()).toBe('요청한 자원에 대한 접근 권한이 없습니다.')
  })
})
