import { afterEach, describe, expect, it, vi } from 'vitest'
import { DOMWrapper, enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import DataSourceView from '@/views/DataSourceView.vue'
import type { DataSource } from '@/api/dataSource'

// 배포 포털에서 옮긴 데이터 소스 화면(S15P31A406-306). API는 Gateway가 배포 플랫폼 백엔드로 보내는 같은 출처 경로입니다.
// 로그인 확인이 꺼진 로컬 모드(VITE_AUTH_BASE_URL 없음)라 요청에 토큰을 붙이지 않습니다.

const SALES: DataSource = {
  dataSourceId: 1,
  target: 'ATHENA_TABLE',
  key: 'sales.daily_sales',
  bucket: null,
  path: null,
  permissions: ['READ'],
  displayName: '일별 판매 실적',
  description: '주유소별 일 판매량',
  dataSchemaFormat: null,
}
const BUCKET: DataSource = {
  dataSourceId: 2,
  target: 'OBJECT_STORAGE',
  key: 'gscode-report',
  bucket: 'gscode-report',
  path: null,
  permissions: ['CREATE', 'READ'],
  displayName: '보고서 파일',
  description: null,
  dataSchemaFormat: null,
}
const PRIVATE_APP_TABLE: DataSource = {
  dataSourceId: 3,
  target: 'SHARED_RDBMS',
  key: null,
  bucket: null,
  path: null,
  permissions: ['PRIVATE_APP_TABLE'],
  displayName: '앱 전용 DB',
  description: null,
  dataSchemaFormat: null,
}
const JSON_SCHEMA = JSON.stringify({
  $schema: 'https://json-schema.org/draft/2020-12/schema',
  type: 'object',
  properties: { date: { type: 'string' } },
})
const NEWS: DataSource = {
  dataSourceId: 4,
  target: 'OBJECT_STORAGE',
  key: 'gscode-report-bucket/news/',
  bucket: 'gscode-report-bucket',
  path: 'news/',
  permissions: ['READ'],
  displayName: '뉴스 보고서',
  description: null,
  dataSchemaFormat: 'JSON_SCHEMA',
}

function errorResponse(
  status: number,
  code: string,
  message: string,
  fields: { field: string; reason: string }[] = [],
): Response {
  return Response.json({ error: { code, message, traceId: 'trace-1', fields } }, { status })
}

/** 입력칸 아래 도움말·오류 글자(aria-describedby) */
function helpOf(field: DOMWrapper<HTMLElement>): string {
  return inBody(`#${field.attributes('aria-describedby')}`).text()
}

/** 응답을 차례로 돌려줍니다. 첫 응답은 데이터 소스 목록(DS-01)입니다. */
function fetchSequence(...responses: Response[]) {
  const mock = vi.fn<typeof fetch>()
  responses.forEach((response) => mock.mockResolvedValueOnce(response))
  return mock
}

async function mountView(fetchMock: ReturnType<typeof fetchSequence>) {
  vi.stubGlobal('fetch', fetchMock)
  const wrapper = mount(DataSourceView, { attachTo: document.body })
  await flushPromises()
  return wrapper
}

/** 대화상자는 body로 옮겨 그려지므로 document에서 찾습니다. */
function inBody(selector: string): DOMWrapper<HTMLElement> {
  const element = document.body.querySelector<HTMLElement>(selector)
  if (!element) throw new Error(`${selector}가 없습니다.`)
  return new DOMWrapper(element)
}

function buttonInBody(text: string): DOMWrapper<HTMLElement> {
  const button = [...document.body.querySelectorAll<HTMLElement>('button')].find(
    (element) => element.textContent?.trim() === text,
  )
  if (!button) throw new Error(`${text} 버튼이 없습니다.`)
  return new DOMWrapper(button)
}

/** x-radio-field · x-checkbox-field의 항목은 라벨 글자로 찾습니다. */
function choiceInBody(type: 'radio' | 'checkbox', text: string): DOMWrapper<HTMLInputElement> {
  const input = [...document.body.querySelectorAll<HTMLInputElement>(`input[type="${type}"]`)].find(
    (element) => element.closest('label')?.textContent?.trim() === text,
  )
  if (!input) throw new Error(`${text} ${type}가 없습니다.`)
  return new DOMWrapper(input)
}

/** x-form-item 라벨은 입력칸의 id를 가리킵니다. */
function labelOf(field: DOMWrapper<HTMLElement>): DOMWrapper<HTMLElement> {
  return inBody(`label[for="${field.attributes('id')}"]`)
}

function dialogAlert(): string | undefined {
  return document
    .querySelector('[role="dialog"] [role="alert"], [role="alertdialog"] [role="alert"]')
    ?.textContent?.trim()
}

async function openCreate(wrapper: Awaited<ReturnType<typeof mountView>>) {
  await buttonInBody('데이터 소스 등록').trigger('click')
  await flushPromises()
  return wrapper
}

enableAutoUnmount(afterEach)
afterEach(() => vi.unstubAllGlobals())

describe('DataSourceView', () => {
  it('데이터 소스의 표시명 · 종류 · 테이블명 · 세부 권한을 보여 준다', async () => {
    const fetchMock = fetchSequence(Response.json({ data: [SALES, BUCKET, PRIVATE_APP_TABLE] }))
    const wrapper = await mountView(fetchMock)

    expect(wrapper.find('h2').text()).toBe('데이터 소스')
    expect(fetchMock).toHaveBeenCalledWith('/api/v1/data-sources', expect.anything())
    const rows = wrapper.findAll('tbody tr')
    expect(
      rows.map((row) =>
        row
          .findAll('td')
          .map((cell) => cell.text())
          .slice(0, 4),
      ),
    ).toEqual([
      ['일별 판매 실적주유소별 일 판매량', 'Athena 테이블', 'sales.daily_sales', '읽기'],
      ['보고서 파일', '오브젝트 스토리지', 'gscode-report', '생성읽기'],
      // 테이블명 없는 앱 전용 DB은 「앱 전용」으로 보여 줍니다.
      ['앱 전용 DB', '공용 PostgreSQL', '앱 전용', '앱 전용 DB'],
    ])
  })

  it('등록한 데이터 소스가 없으면 안내를 보여 준다', async () => {
    const wrapper = await mountView(fetchSequence(Response.json({ data: [] })))

    expect(wrapper.text()).toContain('등록한 데이터 소스가 없습니다.')
  })

  it('목록을 불러오지 못하면 상태 코드에 맞는 안내를 보여 준다', async () => {
    const wrapper = await mountView(
      fetchSequence(errorResponse(403, 'ERR-COMMON-03', '접근 권한이 없습니다.')),
    )

    expect(wrapper.get('[role="alert"]').text()).toBe('권한이 없습니다.')
    expect(wrapper.find('table').exists()).toBe(false)
  })

  it('등록 대화상자에서 입력한 값으로 등록하고 알린 뒤 목록을 다시 불러온다', async () => {
    const fetchMock = fetchSequence(
      Response.json({ data: [] }),
      Response.json({ data: BUCKET }, { status: 201 }),
      Response.json({ data: [BUCKET] }),
    )
    const wrapper = await openCreate(await mountView(fetchMock))

    await choiceInBody('radio', '오브젝트 스토리지').trigger('click')
    expect(labelOf(inBody('[name="key"]')).text()).toBe('버킷·경로')
    // 버킷·폴더·파일 예시를 보여 줍니다.
    expect(inBody('[data-testid="object-key-guide"]').text()).toContain(
      'gscode-report-bucket/news/2026/refining.xml',
    )
    await inBody('[name="key"]').setValue('  gscode-report ')
    await choiceInBody('checkbox', '읽기').trigger('click')
    await choiceInBody('checkbox', '생성').trigger('click')
    await inBody('[name="displayName"]').setValue('보고서 파일')
    await buttonInBody('등록').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenNthCalledWith(
      2,
      '/api/v1/admin/data-sources',
      expect.objectContaining({
        method: 'POST',
        body: JSON.stringify({
          target: 'OBJECT_STORAGE',
          key: 'gscode-report',
          permissions: ['CREATE', 'READ'],
          displayName: '보고서 파일',
          description: null,
          dataSchema: null,
          dataSchemaFormat: null,
        }),
      }),
    )
    expect(fetchMock).toHaveBeenCalledTimes(3)
    expect(wrapper.get('[role="status"]').text()).toBe('보고서 파일을(를) 등록했습니다.')
    expect(wrapper.findAll('tbody tr')[0]?.text()).toContain('보고서 파일')
    expect(document.body.querySelector('#data-source-form')).toBeNull()
  })

  it('필수 값이나 세부 권한이 비면 요청하지 않고 알려 준다', async () => {
    const fetchMock = fetchSequence(Response.json({ data: [] }))
    await openCreate(await mountView(fetchMock))

    await buttonInBody('등록').trigger('click')
    await flushPromises()
    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(dialogAlert()).toBe('표시 항목을 모두 입력해 주세요.')
    expect(inBody('[name="key"]').attributes('aria-invalid')).toBe('true')

    await inBody('[name="key"]').setValue('sales.daily')
    await inBody('[name="displayName"]').setValue('판매')
    await buttonInBody('등록').trigger('click')
    await flushPromises()
    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(dialogAlert()).toBe('세부 권한을 하나 이상 골라 주세요.')
  })

  it('공용 PostgreSQL에 앱 전용 DB 권한만 고르면 테이블명을 비워 null로 보낸다', async () => {
    const fetchMock = fetchSequence(
      Response.json({ data: [] }),
      Response.json({ data: PRIVATE_APP_TABLE }, { status: 201 }),
      Response.json({ data: [PRIVATE_APP_TABLE] }),
    )
    await openCreate(await mountView(fetchMock))

    await choiceInBody('radio', '공용 PostgreSQL').trigger('click')
    // 기존 테이블을 읽는 권한이 섞이면 테이블명이 있어야 합니다.
    await choiceInBody('checkbox', '읽기').trigger('click')
    await choiceInBody('checkbox', '앱 전용 DB').trigger('click')
    await inBody('[name="displayName"]').setValue('앱 전용 DB')
    await buttonInBody('등록').trigger('click')
    await flushPromises()
    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(inBody('[name="key"]').attributes('aria-invalid')).toBe('true')

    await choiceInBody('checkbox', '읽기').trigger('click')
    expect(labelOf(inBody('[name="key"]')).text()).toMatch(/^테이블명\s+선택$/)
    // 도움말은 입력칸의 aria-describedby로 이어집니다.
    const hintId = inBody('[name="key"]').attributes('aria-describedby')
    expect(inBody(`#${hintId}`).text()).toBe(
      '앱 전용 DB는 플랫폼이 앱마다 따로 만들므로 테이블명을 비워 둘 수 있습니다.',
    )
    await buttonInBody('등록').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenNthCalledWith(
      2,
      '/api/v1/admin/data-sources',
      expect.objectContaining({
        body: JSON.stringify({
          target: 'SHARED_RDBMS',
          key: null,
          permissions: ['PRIVATE_APP_TABLE'],
          displayName: '앱 전용 DB',
          description: null,
          dataSchema: null,
          dataSchemaFormat: null,
        }),
      }),
    )
  })

  it('공용 PostgreSQL에 읽기를 고르면 공용 데이터 DB의 테이블명을 적고 읽기만 고르라고 안내한다', async () => {
    const fetchMock = fetchSequence(Response.json({ data: [] }))
    await openCreate(await mountView(fetchMock))

    await choiceInBody('radio', '공용 PostgreSQL').trigger('click')
    await choiceInBody('checkbox', '읽기').trigger('click')

    expect(inBody('[name="key"]').attributes('placeholder')).toBe('예: station_sales')
    const hintId = inBody('[name="key"]').attributes('aria-describedby')
    expect(inBody(`#${hintId}`).text()).toBe(
      '공용 데이터 DB에 있는 테이블 이름(스키마 public)을 그대로 적습니다. 공용 데이터 DB는 읽기 전용이라 세부 권한은 읽기만 고르고, 공개 승인된 앱만 읽습니다.',
    )
  })

  it('공용 PostgreSQL 테이블에 쓰기 권한을 고르면 요청하지 않고 읽기만 고를 수 있다고 알린다', async () => {
    const fetchMock = fetchSequence(Response.json({ data: [] }))
    await openCreate(await mountView(fetchMock))

    await choiceInBody('radio', '공용 PostgreSQL').trigger('click')
    await choiceInBody('checkbox', '읽기').trigger('click')
    await choiceInBody('checkbox', '수정').trigger('click')
    await inBody('[name="key"]').setValue('station_sales')
    await inBody('[name="displayName"]').setValue('주유소 판매')
    await buttonInBody('등록').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(dialogAlert()).toBe(
      '공용 데이터 DB는 읽기 전용이라 세부 권한은 읽기만 고를 수 있습니다.',
    )
  })

  it('Athena 테이블은 Glue 테이블명을 적고 읽기만 고르라고 안내하고, 쓰기 권한을 고르면 요청하지 않는다', async () => {
    const fetchMock = fetchSequence(Response.json({ data: [] }))
    await openCreate(await mountView(fetchMock))

    await choiceInBody('radio', 'Athena 테이블').trigger('click')
    const hintId = inBody('[name="key"]').attributes('aria-describedby')
    expect(inBody(`#${hintId}`).text()).toBe(
      'Glue 데이터 카탈로그의 테이블 이름(테이블 또는 DB.테이블)을 적습니다. Athena 테이블은 읽기 전용이라 세부 권한은 읽기만 고르고, 공개 승인된 앱만 읽습니다.',
    )
    await choiceInBody('checkbox', '읽기').trigger('click')
    await choiceInBody('checkbox', '삭제').trigger('click')
    await inBody('[name="key"]').setValue('station_sales')
    await inBody('[name="displayName"]').setValue('주유소 판매')
    await buttonInBody('등록').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(dialogAlert()).toBe('Athena 테이블은 읽기 전용이라 세부 권한은 읽기만 고를 수 있습니다.')
  })

  it('수정 대화상자는 지금 값으로 채워지고, 고친 값으로 수정한다', async () => {
    const renamed = { ...SALES, displayName: '판매 실적' }
    const fetchMock = fetchSequence(
      Response.json({ data: [SALES] }),
      Response.json({ data: renamed }),
      Response.json({ data: [renamed] }),
    )
    const wrapper = await mountView(fetchMock)

    await wrapper.get('button[aria-label="일별 판매 실적 수정"]').trigger('click')
    await flushPromises()
    expect(inBody('[name="key"]').element).toHaveProperty('value', 'sales.daily_sales')
    expect(choiceInBody('checkbox', '읽기').element.checked).toBe(true)
    await inBody('[name="displayName"]').setValue('판매 실적')
    await buttonInBody('저장').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenNthCalledWith(
      2,
      '/api/v1/admin/data-sources/1',
      expect.objectContaining({
        method: 'PUT',
        body: JSON.stringify({
          target: 'ATHENA_TABLE',
          key: 'sales.daily_sales',
          permissions: ['READ'],
          displayName: '판매 실적',
          description: '주유소별 일 판매량',
          dataSchema: null,
          dataSchemaFormat: null,
        }),
      }),
    )
    expect(wrapper.get('[role="status"]').text()).toBe('판매 실적을(를) 수정했습니다.')
    expect(wrapper.findAll('tbody tr')[0]?.text()).toContain('판매 실적')
  })

  it('데이터 모양을 붙여 넣으면 형식을 자동 판별하고, 관리자가 바꾼 형식으로 보낸다', async () => {
    const fetchMock = fetchSequence(
      Response.json({ data: [] }),
      Response.json({ data: { ...SALES, dataSchemaFormat: 'OTHER', dataSchema: JSON_SCHEMA } }),
      Response.json({ data: [] }),
    )
    await openCreate(await mountView(fetchMock))
    expect(document.body.querySelector('[data-testid="data-schema-format"]')).toBeNull()

    await inBody('[name="key"]').setValue('sales.daily_sales')
    await choiceInBody('checkbox', '읽기').trigger('click')
    await inBody('[name="displayName"]').setValue('일별 판매 실적')
    await inBody('[name="dataSchema"]').setValue(JSON_SCHEMA)
    expect(inBody('[data-testid="data-schema-format"]').text()).toContain('자동 판별')
    expect(choiceInBody('radio', 'JSON Schema').element.checked).toBe(true)

    await inBody('[name="dataSchema"]').setValue(
      '<xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema"/>',
    )
    expect(choiceInBody('radio', 'XSD').element.checked).toBe(true)
    await inBody('[name="dataSchema"]').setValue(JSON_SCHEMA)
    await choiceInBody('radio', '기타').trigger('click')
    expect(inBody('[data-testid="data-schema-format"]').text()).not.toContain('자동 판별')
    await buttonInBody('등록').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenNthCalledWith(
      2,
      '/api/v1/admin/data-sources',
      expect.objectContaining({
        body: JSON.stringify({
          target: 'ATHENA_TABLE',
          key: 'sales.daily_sales',
          permissions: ['READ'],
          displayName: '일별 판매 실적',
          description: null,
          dataSchema: JSON_SCHEMA,
          dataSchemaFormat: 'OTHER',
        }),
      }),
    )
  })

  it('고른 형식의 문서가 아니면 요청하지 않고 데이터 모양 칸에 이유를 보여 준다', async () => {
    const fetchMock = fetchSequence(Response.json({ data: [] }))
    await openCreate(await mountView(fetchMock))

    await inBody('[name="key"]').setValue('sales.daily_sales')
    await choiceInBody('checkbox', '읽기').trigger('click')
    await inBody('[name="displayName"]').setValue('일별 판매 실적')
    await inBody('[name="dataSchema"]').setValue('{"$schema": "x",')
    // 올바른 JSON이 아니라 기타로 판별되므로 JSON Schema를 직접 고릅니다.
    await choiceInBody('radio', 'JSON Schema').trigger('click')
    await buttonInBody('등록').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(inBody('[name="dataSchema"]').attributes('aria-invalid')).toBe('true')
    expect(helpOf(inBody('[name="dataSchema"]'))).toBe(
      '올바른 JSON이 아닙니다. 원문을 확인하거나 형식을 「기타」로 고르세요.',
    )
    expect(dialogAlert()).toBe('표시한 항목을 고쳐 주세요.')

    await inBody('[name="dataSchema"]').setValue(
      '<!DOCTYPE x><xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema"/>',
    )
    // 직접 고른 형식은 원문을 바꿔도 그대로이므로 XSD를 다시 고릅니다.
    await choiceInBody('radio', 'XSD').trigger('click')
    await buttonInBody('등록').trigger('click')
    await flushPromises()
    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(helpOf(inBody('[name="dataSchema"]'))).toBe(
      'DTD(<!DOCTYPE>)는 넣을 수 없습니다. DOCTYPE 선언을 지워 주세요.',
    )
  })

  it('서버가 칸별 오류(400)를 알려 주면 그 입력칸에 보여 준다', async () => {
    await openCreate(
      await mountView(
        fetchSequence(
          Response.json({ data: [] }),
          errorResponse(400, 'ERR-COMMON-01', '잘못된 요청입니다.', [
            { field: 'key', reason: '버킷 이름은 소문자·숫자·하이픈(-)·마침표(.)로 3~63자입니다.' },
          ]),
        ),
      ),
    )

    await choiceInBody('radio', '오브젝트 스토리지').trigger('click')
    await inBody('[name="key"]').setValue('Report_Bucket/news/')
    await choiceInBody('checkbox', '읽기').trigger('click')
    await inBody('[name="displayName"]').setValue('보고서')
    await buttonInBody('등록').trigger('click')
    await flushPromises()

    expect(inBody('[name="key"]').attributes('aria-invalid')).toBe('true')
    expect(helpOf(inBody('[name="key"]'))).toBe(
      '버킷 이름은 소문자·숫자·하이픈(-)·마침표(.)로 3~63자입니다.',
    )
    expect(dialogAlert()).toBe('표시한 항목을 고쳐 주세요.')
  })

  it('데이터 모양이 있는 데이터 소스를 고치면 상세(DS-05)로 원문을 불러와 채운다', async () => {
    const fetchMock = fetchSequence(
      Response.json({ data: [NEWS] }),
      Response.json({ data: { ...NEWS, dataSchema: JSON_SCHEMA } }),
    )
    const wrapper = await mountView(fetchMock)
    expect(wrapper.findAll('tbody tr')[0]?.text()).toContain('JSON Schema')

    await wrapper.get('button[aria-label="뉴스 보고서 수정"]').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenNthCalledWith(2, '/api/v1/data-sources/4', expect.anything())
    expect(inBody('[name="key"]').element).toHaveProperty('value', 'gscode-report-bucket/news/')
    expect(inBody('[name="dataSchema"]').element).toHaveProperty('value', JSON_SCHEMA)
    expect(choiceInBody('radio', 'JSON Schema').element.checked).toBe(true)
  })

  it('상세(DS-05)를 불러오지 못하면 데이터 모양 원문이 지워지지 않도록 저장을 막는다', async () => {
    const fetchMock = fetchSequence(
      Response.json({ data: [NEWS] }),
      errorResponse(500, 'ERR-COMMON-99', '서버 오류가 발생했습니다.'),
    )
    const wrapper = await mountView(fetchMock)

    await wrapper.get('button[aria-label="뉴스 보고서 수정"]').trigger('click')
    await flushPromises()

    expect(dialogAlert()).toContain('저장한 데이터 모양을 불러오지 못해 지금은 저장할 수 없습니다.')
    expect(buttonInBody('저장').attributes('disabled')).toBeDefined()
    await inBody('#data-source-form').trigger('submit')
    await flushPromises()
    expect(fetchMock).toHaveBeenCalledTimes(2)
  })

  it('앞서 연 데이터 소스의 상세가 늦게 와도 지금 연 창의 원문을 받기 전에는 저장할 수 없다', async () => {
    const WEATHER: DataSource = {
      ...NEWS,
      dataSourceId: 5,
      key: 'gscode-report-bucket/weather/',
      path: 'weather/',
      displayName: '날씨 보고서',
    }
    const answers: ((response: Response) => void)[] = []
    const fetchMock = fetchSequence(Response.json({ data: [NEWS, WEATHER] }))
    fetchMock.mockImplementation(() => new Promise((resolve) => answers.push(resolve)))
    const wrapper = await mountView(fetchMock)

    await wrapper.get('button[aria-label="뉴스 보고서 수정"]').trigger('click')
    await flushPromises()
    await buttonInBody('취소').trigger('click')
    await wrapper.get('button[aria-label="날씨 보고서 수정"]').trigger('click')
    await flushPromises()
    // 뉴스 보고서의 상세가 늦게 옵니다. 날씨 보고서의 원문은 아직 오지 않았습니다.
    answers[0]?.(Response.json({ data: { ...NEWS, dataSchema: JSON_SCHEMA } }))
    await flushPromises()

    expect(inBody('[name="key"]').element).toHaveProperty('value', 'gscode-report-bucket/weather/')
    expect(buttonInBody('저장').attributes('disabled')).toBeDefined()

    answers[1]?.(Response.json({ data: { ...WEATHER, dataSchema: JSON_SCHEMA } }))
    await flushPromises()
    expect(inBody('[name="dataSchema"]').element).toHaveProperty('value', JSON_SCHEMA)
    expect(buttonInBody('저장').attributes('disabled')).toBeUndefined()
  })

  it('같은 테이블명이 있으면(409) 서버의 안내를 대화상자에 보여 주고 창을 닫지 않는다', async () => {
    const wrapper = await mountView(
      fetchSequence(
        Response.json({ data: [SALES] }),
        errorResponse(
          409,
          'ERR-DS-02',
          '같은 종류에 같은 테이블명·버킷의 데이터 소스가 이미 있습니다.',
        ),
      ),
    )

    await wrapper.get('button[aria-label="일별 판매 실적 수정"]').trigger('click')
    await flushPromises()
    await buttonInBody('저장').trigger('click')
    await flushPromises()

    expect(dialogAlert()).toBe('같은 종류에 같은 테이블명·버킷의 데이터 소스가 이미 있습니다.')
    expect(document.body.querySelector('#data-source-form')).not.toBeNull()
  })

  it('쓰지 않는 데이터 소스를 삭제하면 알리고 목록을 다시 불러온다', async () => {
    const fetchMock = fetchSequence(
      Response.json({ data: [SALES] }),
      new Response(null, { status: 204 }),
      Response.json({ data: [] }),
    )
    const wrapper = await mountView(fetchMock)

    await wrapper.get('button[aria-label="일별 판매 실적 삭제"]').trigger('click')
    await flushPromises()
    expect(document.body.textContent).toContain('일별 판매 실적을(를) 삭제할까요?')
    await buttonInBody('삭제').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenNthCalledWith(
      2,
      '/api/v1/admin/data-sources/1',
      expect.objectContaining({ method: 'DELETE' }),
    )
    expect(fetchMock).toHaveBeenCalledTimes(3)
    expect(wrapper.get('[role="status"]').text()).toBe('일별 판매 실적을(를) 삭제했습니다.')
    expect(wrapper.text()).toContain('등록한 데이터 소스가 없습니다.')
  })

  it('쓰고 있는 데이터 소스(409)는 대화상자를 닫고 위쪽에 이유를 알린 뒤 다시 불러온다', async () => {
    const fetchMock = fetchSequence(
      Response.json({ data: [SALES] }),
      errorResponse(409, 'ERR-DS-03', '사용 중인 데이터 소스는 삭제할 수 없습니다.'),
      Response.json({ data: [SALES] }),
    )
    const wrapper = await mountView(fetchMock)

    await wrapper.get('button[aria-label="일별 판매 실적 삭제"]').trigger('click')
    await flushPromises()
    await buttonInBody('삭제').trigger('click')
    await flushPromises()

    expect(document.querySelector('[role="alertdialog"]')).toBeNull()
    expect(wrapper.get('[role="alert"]').text()).toBe('사용 중인 데이터 소스는 삭제할 수 없습니다.')
    expect(fetchMock).toHaveBeenCalledTimes(3)
    expect(wrapper.findAll('tbody tr')).toHaveLength(1)
  })

  it('관리자가 아니라 거부되면(403) 대화상자에 권한 안내를 보여 준다', async () => {
    const wrapper = await mountView(
      fetchSequence(
        Response.json({ data: [SALES] }),
        errorResponse(403, 'ERR-COMMON-03', '접근 권한이 없습니다.'),
      ),
    )

    await wrapper.get('button[aria-label="일별 판매 실적 삭제"]').trigger('click')
    await flushPromises()
    await buttonInBody('삭제').trigger('click')
    await flushPromises()

    expect(dialogAlert()).toBe('권한이 없습니다.')
  })
})
