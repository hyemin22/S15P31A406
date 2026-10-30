import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import AppDatabaseCard from '@/components/service/AppDatabaseCard.vue'
import { ApiError } from '@/api/client'
import type * as appDatabaseApi from '@/api/appDatabase'
import {
  getAppDatabase,
  getAppDatabaseTables,
  getAppSqlLogs,
  runAdminSql,
  vacuumAppTable,
  type AppDatabaseStatus,
  type AppDatabaseTables,
  type AppSqlResult,
} from '@/api/appDatabase'

vi.mock('@/api/appDatabase', () => ({
  WRITE_CONFIRM_REQUIRED: 'ERR-ADB-03',
  getAppDatabase: vi.fn<typeof appDatabaseApi.getAppDatabase>(),
  getAppDatabaseTables: vi.fn<typeof appDatabaseApi.getAppDatabaseTables>(),
  getAppSqlLogs: vi.fn<typeof appDatabaseApi.getAppSqlLogs>(),
  runAdminSql: vi.fn<typeof appDatabaseApi.runAdminSql>(),
  vacuumAppTable: vi.fn<typeof appDatabaseApi.vacuumAppTable>(),
}))

const MB = 1024 * 1024

const STATUS: AppDatabaseStatus = {
  projectId: 12,
  available: true,
  sizeLimitBytes: 500 * MB,
  promoting: false,
  databases: [
    {
      env: 'DEV',
      exists: true,
      sizeBytes: 12 * MB,
      sizeMeasuredAt: '2026-10-29T10:00:00+09:00',
      createdAt: '2026-10-28T10:00:00+09:00',
      migrationVersion: '3',
    },
    {
      env: 'PROD',
      exists: true,
      sizeBytes: 450 * MB,
      sizeMeasuredAt: '2026-10-29T10:00:00+09:00',
      createdAt: '2026-10-20T10:00:00+09:00',
      migrationVersion: '3',
    },
  ],
}

const TABLES: AppDatabaseTables = {
  env: 'DEV',
  truncated: false,
  tables: [
    {
      name: 'items',
      kind: 'TABLE',
      comment: null,
      columns: [{ name: 'id', type: 'bigint', nullable: false, primaryKey: true, comment: null }],
    },
    { name: 'item_names', kind: 'VIEW', comment: null, columns: [] },
    { name: 'orders', kind: 'TABLE', comment: null, columns: [] },
  ],
}

const SELECT_RESULT: AppSqlResult = {
  env: 'DEV',
  hasResultSet: true,
  columns: [
    { name: 'id', type: 'int8' },
    { name: 'name', type: 'text' },
  ],
  rows: [
    ['1', 'a'],
    ['2', null],
  ],
  rowCount: 2,
  truncated: false,
  durationMs: 7,
  write: null,
}

async function mountCard() {
  const wrapper = mount(AppDatabaseCard, {
    props: { projectId: 12, appName: '데이터 API' },
    attachTo: document.body,
  })
  await flushPromises()
  return wrapper
}

/** 대화상자는 body로 옮겨 그려지므로 문서 전체에서 찾습니다. */
function buttonByText(text: string): HTMLButtonElement {
  const button = Array.from(document.querySelectorAll('button')).find(
    (element) => element.textContent?.trim() === text,
  )
  if (!button) throw new Error(`${text} 버튼이 없습니다`)
  return button
}

async function click(text: string) {
  buttonByText(text).click()
  await flushPromises()
}

async function typeSql(wrapper: Awaited<ReturnType<typeof mountCard>>, sql: string) {
  await wrapper.find('#app-db-sql').setValue(sql)
}

enableAutoUnmount(afterEach)

beforeEach(() => {
  vi.clearAllMocks()
  vi.mocked(getAppDatabase).mockResolvedValue(STATUS)
  vi.mocked(getAppDatabaseTables).mockResolvedValue(TABLES)
})

describe('AppDatabaseCard 상태와 스키마', () => {
  it('앱 DB를 쓸 수 없는 앱이면 카드를 그리지 않는다', async () => {
    vi.mocked(getAppDatabase).mockResolvedValue({ ...STATUS, available: false })

    const wrapper = await mountCard()

    expect(wrapper.text()).not.toContain('앱 DB')
    expect(getAppDatabaseTables).not.toHaveBeenCalled()
  })

  it('테스트 DB의 크기 · 한도와 테이블을 보여 주고 공개 DB로 바꿀 수 있다', async () => {
    const wrapper = await mountCard()

    expect(wrapper.find('[data-testid="app-db-size"]').text()).toBe('12MB / 500MB')
    expect(wrapper.text()).toContain('V3')
    expect(wrapper.findAll('[data-testid="app-db-table"]').map((item) => item.text())).toEqual([
      expect.stringContaining('items'),
      expect.stringContaining('item_names'),
      expect.stringContaining('orders'),
    ])
    expect(getAppDatabaseTables).toHaveBeenLastCalledWith(12, 'DEV')

    await click('공개 DB')

    expect(getAppDatabaseTables).toHaveBeenLastCalledWith(12, 'PROD')
    expect(wrapper.find('[data-testid="app-db-size"]').text()).toBe('450MB / 500MB')
  })

  it('상태를 불러오지 못하면 이유를 보여 준다', async () => {
    vi.mocked(getAppDatabase).mockRejectedValue(new ApiError(403, 'ERR-COMMON-03', '권한 없음'))

    const wrapper = await mountCard()

    expect(wrapper.find('[role="alert"]').text()).toContain('권한이 없습니다.')
  })
})

describe('AppDatabaseCard SQL 실행(SQL-02)', () => {
  it('문장을 실행해 결과 표를 보여 준다', async () => {
    vi.mocked(runAdminSql).mockResolvedValue(SELECT_RESULT)
    const wrapper = await mountCard()

    await typeSql(wrapper, 'SELECT id, name FROM items')
    await click('실행')

    expect(runAdminSql).toHaveBeenCalledWith(12, 'DEV', 'SELECT id, name FROM items', false)
    expect(wrapper.find('[data-testid="app-db-result-summary"]').text()).toContain('2행')
    const rows = wrapper.findAll('[data-testid="app-db-result"] tbody tr')
    expect(rows).toHaveLength(2)
    expect(rows[1]?.text()).toContain('NULL')
  })

  it('테이블의 조회 버튼은 SELECT 문장을 넣는다', async () => {
    const wrapper = await mountCard()

    await wrapper.find('[aria-label="items 조회 문장 넣기"]').trigger('click')

    expect((wrapper.find('#app-db-sql').element as HTMLTextAreaElement).value).toBe(
      'SELECT * FROM "items" LIMIT 100',
    )
  })

  it('DB가 거절하면 메시지와 SQLSTATE를 보여 준다', async () => {
    vi.mocked(runAdminSql).mockRejectedValue(
      new ApiError(400, 'ERR-ADB-05', 'SQL을 실행하지 못했습니다.', null, [
        { field: 'sql', reason: 'relation "nope" does not exist (SQLSTATE 42P01 위치 15)' },
      ]),
    )
    const wrapper = await mountCard()

    await typeSql(wrapper, 'SELECT * FROM nope')
    await click('실행')

    const alert = wrapper.find('[role="alert"]').text()
    expect(alert).toContain('SQL을 실행하지 못했습니다.')
    expect(alert).toContain('SQLSTATE 42P01')
  })

  it('공개 DB의 쓰기는 앱 이름을 입력해야 확인해 다시 보낸다', async () => {
    vi.mocked(runAdminSql)
      .mockRejectedValueOnce(new ApiError(409, 'ERR-ADB-03', '확인이 필요합니다.'))
      .mockResolvedValueOnce({
        ...SELECT_RESULT,
        env: 'PROD',
        hasResultSet: false,
        columns: [],
        rows: [],
        rowCount: 0,
        write: true,
      })
    const wrapper = await mountCard()
    await click('공개 DB')

    await typeSql(wrapper, 'ALTER TABLE items ADD COLUMN memo text')
    await click('실행')

    expect(document.body.textContent).toContain('공개 DB를 바꿀까요?')
    expect(document.body.textContent).toContain('마이그레이션')
    const confirm = document.querySelector<HTMLButtonElement>('[data-app-db-confirm]')
    expect(confirm?.disabled).toBe(true)

    const input = document.querySelector<HTMLInputElement>('[aria-label="앱 이름 확인"]')
    if (!input) throw new Error('앱 이름 입력칸이 없습니다')
    input.value = '데이터 API'
    input.dispatchEvent(new Event('input'))
    await flushPromises()
    expect(confirm?.disabled).toBe(false)
    confirm?.click()
    await flushPromises()

    expect(runAdminSql).toHaveBeenLastCalledWith(
      12,
      'PROD',
      'ALTER TABLE items ADD COLUMN memo text',
      true,
    )
    expect(wrapper.find('[data-testid="app-db-result-summary"]').text()).toContain(
      '0행을 바꿨습니다',
    )
    // 구조가 바뀌었을 수 있어 스키마를 다시 읽습니다.
    expect(getAppDatabaseTables).toHaveBeenCalledTimes(3)
  })
})

describe('AppDatabaseCard 공간 정리(ADB-03)', () => {
  it('뷰를 빼고 테이블마다 차례로 정리하고, 실패한 테이블은 이유와 함께 알린다', async () => {
    vi.mocked(vacuumAppTable)
      .mockResolvedValueOnce({
        env: 'DEV',
        table: 'items',
        beforeBytes: 30 * MB,
        afterBytes: 10 * MB,
        databaseSizeBytes: 20 * MB,
        durationMs: 1200,
      })
      .mockRejectedValueOnce(
        new ApiError(400, 'ERR-ADB-05', 'SQL을 실행하지 못했습니다.', null, [
          {
            field: 'sql',
            reason: '다른 작업이 잡고 있는 잠금을 3초 안에 얻지 못했습니다. (SQLSTATE 55P03)',
          },
        ]),
      )
    const wrapper = await mountCard()

    await click('공간 정리')
    expect(document.body.textContent).toContain('테이블 2개를')
    expect(vacuumAppTable).not.toHaveBeenCalled()
    document.querySelector<HTMLButtonElement>('[data-app-db-vacuum-confirm]')?.click()
    await flushPromises()

    expect(vi.mocked(vacuumAppTable).mock.calls).toEqual([
      [12, 'DEV', 'items'],
      [12, 'DEV', 'orders'],
    ])
    const summary = wrapper.find('[data-testid="app-db-vacuum-summary"]').text()
    expect(summary).toContain('20MB를 되찾았습니다')
    expect(summary).toContain('1개 테이블은 정리하지 못했습니다')
    expect(summary).toContain('orders')
    expect(summary).toContain('SQLSTATE 55P03')
    // 바뀐 크기를 다시 읽습니다.
    expect(getAppDatabase).toHaveBeenCalledTimes(2)
  })

  it('공개 승인 전환 중에는 공개 DB를 정리할 수 없다', async () => {
    vi.mocked(getAppDatabase).mockResolvedValue({ ...STATUS, promoting: true })
    const wrapper = await mountCard()

    expect(buttonByText('공간 정리').disabled).toBe(false)
    await click('공개 DB')

    expect(buttonByText('공간 정리').disabled).toBe(true)
    expect(wrapper.text()).toContain('공개 승인 전환 중')
  })
})

describe('AppDatabaseCard 실행 기록(SQL-03)', () => {
  it('담당자 · 관리자 실행 기록을 최근 것부터 보여 준다', async () => {
    vi.mocked(getAppSqlLogs).mockResolvedValue([
      {
        auditId: 2,
        env: 'DEV',
        memberId: 1,
        memberName: '관리자',
        account: 'ADMIN',
        statement: 'VACUUM FULL public."items"',
        write: true,
        rowCount: null,
        durationMs: 1200,
        sqlState: '00000',
        executedAt: '2026-10-29T10:05:00+09:00',
      },
      {
        auditId: 1,
        env: 'DEV',
        memberId: 7,
        memberName: '박민수',
        account: 'RW',
        statement: 'SELECT 1',
        write: null,
        rowCount: 1,
        durationMs: 3,
        sqlState: '00000',
        executedAt: '2026-10-29T10:00:00+09:00',
      },
    ])
    await mountCard()

    await click('실행 기록')

    expect(getAppSqlLogs).toHaveBeenCalledWith(12, 'DEV')
    const items = Array.from(document.querySelectorAll('[data-testid="app-db-audit"]')).map(
      (item) => item.textContent ?? '',
    )
    expect(items).toHaveLength(2)
    expect(items[0]).toContain('관리자')
    expect(items[0]).toContain('2026.10.29 10:05')
    expect(items[0]).toContain('VACUUM FULL')
    expect(items[1]).toContain('박민수')
    expect(items[1]).toContain('성공 · 1행')
  })
})
