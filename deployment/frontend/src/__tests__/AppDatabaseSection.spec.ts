// 앱 상세의 앱 DB 카드(ADB-01 · 02, SQL-01 · 03). 플랫폼 API는 fetch를 바꿔 흉내 냅니다.
vi.mock('@/auth/runtime', () => ({
  getSession: () => ({
    ensure: async () => {},
    getAccessToken: () => 'test-access-token',
    invalidate: vi.fn<() => void>(),
  }),
}))

import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'

import type { AppDatabaseStatus, AppDatabaseTables, AppSqlResult } from '../api/appDatabase'
import type { ProjectDetail } from '../api/project'
import AppDatabaseSection from '../components/project/AppDatabaseSection.vue'

const PROJECT = { projectId: 3, name: '판매 실적', type: 'FE_BE' } as ProjectDetail

function status(overrides: Partial<AppDatabaseStatus> = {}): AppDatabaseStatus {
  return {
    projectId: 3,
    available: true,
    sizeLimitBytes: 524288000,
    promoting: false,
    databases: [
      {
        env: 'DEV',
        exists: true,
        sizeBytes: 12 * 1024 * 1024,
        sizeMeasuredAt: '2026-10-29T09:00:00+09:00',
        createdAt: '2026-10-29T08:00:00+09:00',
        migrationVersion: '3',
      },
      {
        env: 'PROD',
        exists: true,
        sizeBytes: 450 * 1024 * 1024,
        sizeMeasuredAt: null,
        createdAt: null,
        migrationVersion: null,
      },
    ],
    ...overrides,
  }
}

const TABLES: AppDatabaseTables = {
  env: 'DEV',
  truncated: false,
  tables: [
    {
      name: 'orders',
      kind: 'TABLE',
      comment: null,
      columns: [
        { name: 'id', type: 'bigint', nullable: false, primaryKey: true, comment: null },
        { name: 'memo', type: 'text', nullable: true, primaryKey: false, comment: '메모' },
      ],
    },
  ],
}

const RESULT: AppSqlResult = {
  env: 'DEV',
  hasResultSet: true,
  columns: [
    { name: 'id', type: 'int8' },
    { name: 'memo', type: 'text' },
  ],
  rows: [
    ['1', null],
    ['2', '두 번째'],
  ],
  rowCount: 2,
  truncated: false,
  durationMs: 12,
  write: null,
}

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

type Handler = (body: { sql: string; confirmWrite: boolean }) => Response

/** ADB-01 · 02는 고정 응답, SQL-01은 query로 정합니다. */
function fetchFor(state: AppDatabaseStatus | Response = status(), query?: Handler) {
  return vi.fn<typeof fetch>(async (input, init) => {
    const url = String(input)
    if (url === '/api/v1/projects/3/database') {
      return state instanceof Response ? state : jsonResponse(200, { data: state })
    }
    if (/\/database\/(dev|prod)\/tables$/.test(url)) return jsonResponse(200, { data: TABLES })
    if (/\/database\/(dev|prod)\/query$/.test(url) && init?.method === 'POST') {
      return query!(JSON.parse(String(init.body)))
    }
    if (url.includes('/database/query-logs')) {
      return jsonResponse(200, {
        data: [
          {
            auditId: 1,
            env: 'DEV',
            memberId: 11,
            memberName: '홍길동',
            account: 'RW',
            statement: 'SELECT 1',
            write: null,
            rowCount: 1,
            durationMs: 3,
            sqlState: '00000',
            executedAt: '2026-10-29T09:10:00+09:00',
          },
        ],
        page: 1,
        totalCount: 1,
      })
    }
    throw new Error(`예상하지 못한 호출: ${url}`)
  })
}

async function mountSection(fetchMock: ReturnType<typeof fetchFor>, editable = true) {
  vi.stubGlobal('fetch', fetchMock)
  const wrapper = mount(AppDatabaseSection, {
    props: { project: PROJECT, editable },
    attachTo: document.body,
  })
  await flushPromises()
  return wrapper
}

function button(wrapper: Awaited<ReturnType<typeof mountSection>>, label: string) {
  const found = wrapper.findAll('button').find((b) => b.text().trim() === label)
  if (!found) throw new Error(`${label} 버튼이 없습니다.`)
  return found
}

function queryBodies(fetchMock: ReturnType<typeof fetchFor>) {
  return fetchMock.mock.calls
    .filter(([, init]) => init?.method === 'POST')
    .map(([input, init]) => ({ url: String(input), ...JSON.parse(String(init?.body)) }))
}

afterEach(() => {
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('AppDatabaseSection', () => {
  it('앱 DB를 쓸 수 없는 앱이면 카드를 그리지 않는다', async () => {
    const wrapper = await mountSection(fetchFor(status({ available: false })))
    expect(wrapper.text()).toBe('')
  })

  it('정적 앱은 API를 부르지 않는다', async () => {
    const fetchMock = fetchFor()
    vi.stubGlobal('fetch', fetchMock)
    mount(AppDatabaseSection, {
      props: { project: { ...PROJECT, type: 'STATIC_WEBSITE' } as ProjectDetail, editable: true },
    })
    await flushPromises()
    expect(fetchMock).not.toHaveBeenCalled()
  })

  it('크기 · 마이그레이션 버전과 스키마 트리를 보여 준다', async () => {
    const wrapper = await mountSection(fetchFor())
    expect(wrapper.get('[data-testid=app-db-size]').text()).toBe('12MB / 500MB')
    expect(wrapper.text()).toContain('V3')
    const table = wrapper.get('[data-testid=app-db-table]')
    expect(table.text()).toContain('orders')
    expect(table.text()).toContain('memo')
    expect(table.text()).toContain('· 메모')
    expect(table.find('[aria-label="기본 키"]').exists()).toBe(true)
  })

  it('조회 결과를 표로 보여 주고 NULL을 구분한다', async () => {
    const fetchMock = fetchFor(status(), () => jsonResponse(200, { data: RESULT }))
    const wrapper = await mountSection(fetchMock)
    await button(wrapper, '조회').trigger('click')
    expect((wrapper.get('#app-db-sql').element as HTMLTextAreaElement).value).toBe(
      'SELECT * FROM "orders" LIMIT 100',
    )
    await button(wrapper, '실행').trigger('click')
    await flushPromises()

    expect(queryBodies(fetchMock)).toEqual([
      {
        url: '/api/v1/projects/3/database/dev/query',
        sql: 'SELECT * FROM "orders" LIMIT 100',
        confirmWrite: false,
      },
    ])
    const rows = wrapper.findAll('[data-testid=app-db-result] tbody tr')
    expect(rows).toHaveLength(2)
    expect(rows[0]!.text()).toContain('NULL')
    expect(wrapper.get('[data-testid=app-db-result-summary]').text()).toContain('2행')
  })

  it('공개 DB 쓰기는 앱 이름을 입력한 뒤에만 confirmWrite로 다시 보낸다', async () => {
    const fetchMock = fetchFor(status(), (body) =>
      body.confirmWrite
        ? jsonResponse(200, {
            data: {
              ...RESULT,
              env: 'PROD',
              hasResultSet: false,
              rows: [],
              columns: [],
              rowCount: 1,
              write: true,
            },
          })
        : jsonResponse(409, { error: { code: 'ERR-ADB-03', message: '확인 필요' } }),
    )
    const wrapper = await mountSection(fetchMock)
    await button(wrapper, '공개 DB').trigger('click')
    await flushPromises()
    await wrapper.get('#app-db-sql').setValue('DELETE FROM orders WHERE id = 1')
    await button(wrapper, '실행').trigger('click')
    await flushPromises()

    const confirm = document.querySelector<HTMLButtonElement>('[data-app-db-confirm]')!
    expect(document.body.textContent).toContain('공개 DB의 데이터를 바꿀까요?')
    expect(confirm.disabled).toBe(true)
    const input = document.querySelector<HTMLInputElement>('input[aria-label="앱 이름 확인"]')!
    input.value = '판매'
    input.dispatchEvent(new Event('input'))
    await flushPromises()
    expect(confirm.disabled).toBe(true)
    input.value = '판매 실적'
    input.dispatchEvent(new Event('input'))
    await flushPromises()
    expect(confirm.disabled).toBe(false)
    confirm.click()
    await flushPromises()

    expect(queryBodies(fetchMock).map((call) => [call.url, call.confirmWrite])).toEqual([
      ['/api/v1/projects/3/database/prod/query', false],
      ['/api/v1/projects/3/database/prod/query', true],
    ])
    expect(wrapper.get('[data-testid=app-db-result-summary]').text()).toContain('1행을 바꿨습니다')
  })

  it('DB가 거절한 문장은 DB 메시지를 함께 보여 준다', async () => {
    const wrapper = await mountSection(
      fetchFor(status(), () =>
        jsonResponse(400, {
          error: {
            code: 'ERR-ADB-05',
            message: 'SQL을 실행하지 못했습니다.',
            fields: [
              { field: 'sql', reason: 'relation "x" does not exist (SQLSTATE 42P01 위치 15)' },
            ],
          },
        }),
      ),
    )
    await wrapper.get('#app-db-sql').setValue('SELECT * FROM x')
    await button(wrapper, '실행').trigger('click')
    await flushPromises()
    expect(wrapper.get('[role=alert]').text()).toContain('SQLSTATE 42P01')
  })

  it('관리자는 실행 칸 없이 상태 · 스키마 · 기록만 본다', async () => {
    const wrapper = await mountSection(fetchFor(), false)
    expect(wrapper.find('#app-db-sql').exists()).toBe(false)
    expect(wrapper.text()).toContain('SQL은 담당 현업자만 실행합니다.')
    await button(wrapper, '실행 기록').trigger('click')
    await flushPromises()
    expect(document.querySelectorAll('[data-testid=app-db-audit]')).toHaveLength(1)
  })

  it('전환 중이면 공개 DB가 조회만 된다고 알린다', async () => {
    const wrapper = await mountSection(fetchFor(status({ promoting: true })))
    await button(wrapper, '공개 DB').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('공개 승인 전환 중이라 공개 DB는 조회만 할 수 있습니다.')
  })
})
