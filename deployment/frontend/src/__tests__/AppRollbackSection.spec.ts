// 앱 상세의 「이전 버전으로 되돌리기」(DEP-12 · 13). 플랫폼 API는 fetch를 바꿔 흉내 냅니다.
vi.mock('@/auth/runtime', () => ({
  getSession: () => ({
    ensure: async () => {},
    getAccessToken: () => 'test-access-token',
    invalidate: vi.fn<() => void>(),
  }),
}))

import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'

import type { ProjectDetail } from '../api/project'
import type { Rollback, RollbackVersions } from '../api/rollback'
import AppRollbackSection from '../components/project/AppRollbackSection.vue'

const PROJECT = {
  projectId: 3,
  name: '판매 실적',
  type: 'FE_BE',
  status: 'OPERATING',
} as ProjectDetail
const IMAGE_A = `registry.example.com/apps/sales-3@sha256:${'a'.repeat(64)}`
const IMAGE_B = `registry.example.com/apps/sales-3@sha256:${'b'.repeat(64)}`
const IMAGE_C = `registry.example.com/apps/sales-3@sha256:${'c'.repeat(64)}`

function versions(overrides: Partial<RollbackVersions> = {}): RollbackVersions {
  return {
    projectId: 3,
    currentImageName: IMAGE_B,
    appDatabase: false,
    blockedReason: null,
    versions: [
      {
        publishRequestId: 21,
        imageName: IMAGE_A,
        changeLog: '월별 차트 추가',
        approvedAt: '2026-10-30T10:00:00+09:00',
        available: true,
        unavailableReason: null,
        backupCreatedAt: null,
        backupExpiresAt: null,
      },
    ],
    rollback: null,
    ...overrides,
  }
}

function rollback(overrides: Partial<Rollback> = {}): Rollback {
  return {
    rollbackId: 7,
    publishRequestId: 21,
    imageName: IMAGE_A,
    fromImageName: IMAGE_B,
    restoresDatabase: false,
    status: 'IN_PROGRESS',
    step: 'DEPLOY',
    error: null,
    requestedAt: '2026-11-03T10:00:00+09:00',
    finishedAt: null,
    ...overrides,
  }
}

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

/** DEP-12는 차례로 [states]를, DEP-13은 [start]를 돌려줍니다. */
function fetchFor(states: RollbackVersions[], start?: () => Response) {
  let index = 0
  return vi.fn<typeof fetch>(async (input, init) => {
    const url = String(input)
    if (url === '/api/v1/projects/3/versions') {
      const state = states[Math.min(index, states.length - 1)]
      index += 1
      return jsonResponse(200, { data: state })
    }
    if (url === '/api/v1/projects/3/rollback' && init?.method === 'POST') return start!()
    throw new Error(`예상하지 못한 호출: ${url}`)
  })
}

async function mountSection(fetchMock: ReturnType<typeof fetchFor>) {
  vi.stubGlobal('fetch', fetchMock)
  const wrapper = mount(AppRollbackSection, {
    props: { project: PROJECT },
    attachTo: document.body,
  })
  mounted.push(wrapper)
  await flushPromises()
  return wrapper
}

const mounted: VueWrapper[] = []

/** 띄운 카드를 모두 내린 뒤 body를 비웁니다. DOM만 비우면 살아 있는 카드가 다시 그려지다 사라진 노드를 만나 오류가 납니다. */
function unmountAll() {
  mounted.splice(0).forEach((wrapper) => {
    if (!wrapper.vm.$.isUnmounted) wrapper.unmount()
  })
  document.body.innerHTML = ''
}

function rollbackBodies(fetchMock: ReturnType<typeof fetchFor>) {
  return fetchMock.mock.calls
    .filter(([, init]) => init?.method === 'POST')
    .map(([, init]) => JSON.parse(String(init?.body)))
}

function confirmButton() {
  return document.querySelector<HTMLButtonElement>('[data-rollback-confirm]')!
}

afterEach(() => {
  vi.useRealTimers()
  unmountAll()
  vi.unstubAllGlobals()
})

describe('AppRollbackSection', () => {
  it('되돌릴 수 있는 이전 버전과 되돌릴 수 없는 까닭을 보여 준다', async () => {
    const wrapper = await mountSection(
      fetchFor([
        versions({
          versions: [
            ...versions().versions,
            {
              publishRequestId: 20,
              imageName: IMAGE_C,
              changeLog: '첫 공개',
              approvedAt: '2026-10-20T10:00:00+09:00',
              available: false,
              unavailableReason: '산출물이 digest로 고정되지 않아 되돌릴 수 없습니다.',
              backupCreatedAt: null,
              backupExpiresAt: null,
            },
          ],
        }),
      ]),
    )
    const rows = wrapper.findAll('[data-testid=rollback-versions] tbody tr')
    expect(rows).toHaveLength(2)
    expect(rows[0]!.text()).toContain('2026.10.30')
    expect(rows[0]!.text()).toContain('월별 차트 추가')
    expect(rows[0]!.find('button').attributes('disabled')).toBeUndefined()
    expect(rows[1]!.text()).toContain('digest로 고정되지 않아')
    expect(rows[1]!.find('button').attributes('disabled')).toBeDefined()
  })

  it('이전 버전이 없으면 안내만 보여 준다', async () => {
    const wrapper = await mountSection(fetchFor([versions({ versions: [] })]))
    expect(wrapper.get('[data-testid=rollback-empty]').text()).toContain(
      '되돌릴 이전 버전이 없습니다',
    )
  })

  it('지금 되돌릴 수 없으면 까닭을 보여 주고 버튼을 막는다', async () => {
    const wrapper = await mountSection(
      fetchFor([versions({ blockedReason: '공개 심사 중에는 되돌릴 수 없습니다.' })]),
    )
    expect(wrapper.text()).toContain('공개 심사 중에는 되돌릴 수 없습니다.')
    expect(
      wrapper.get('[data-testid=rollback-versions] tbody tr button').attributes('disabled'),
    ).toBeDefined()
  })

  it('앱 DB가 없는 앱은 확인 창에서 바로 되돌리기를 시작하고 진행 상황을 보여 준다', async () => {
    const fetchMock = fetchFor(
      [
        versions(),
        versions({ rollback: rollback(), blockedReason: '이전 버전으로 되돌리는 중입니다.' }),
      ],
      () => jsonResponse(202, { data: rollback() }),
    )
    const wrapper = await mountSection(fetchMock)
    await wrapper.get('[data-testid=rollback-versions] tbody tr button').trigger('click')
    await flushPromises()

    expect(document.body.textContent).toContain('이 버전으로 되돌릴까요?')
    expect(document.querySelector('[data-testid=rollback-data-loss]')).toBeNull()
    expect(confirmButton().disabled).toBe(false)
    confirmButton().click()
    await flushPromises()

    expect(rollbackBodies(fetchMock)).toEqual([{ targetVersion: 21, confirmDataLoss: false }])
    expect(wrapper.get('[data-testid=rollback-progress]').text()).toContain('이전 버전 띄우기')
  })

  it('앱 DB를 쓰는 앱은 그 뒤 데이터가 사라진다는 확인을 받아야 되돌린다', async () => {
    const state = versions({
      appDatabase: true,
      versions: [
        {
          ...versions().versions[0]!,
          backupCreatedAt: '2026-11-01T09:30:00+09:00',
          backupExpiresAt: '2027-01-30T09:30:00+09:00',
        },
      ],
    })
    const fetchMock = fetchFor([state], () =>
      jsonResponse(202, { data: rollback({ restoresDatabase: true, step: 'RESERVE_SPACE' }) }),
    )
    const wrapper = await mountSection(fetchMock)
    expect(wrapper.text()).toContain('공개 DB 백업으로 함께 되돌립니다')
    await wrapper.get('[data-testid=rollback-versions] tbody tr button').trigger('click')
    await flushPromises()

    const warning = document.querySelector('[data-testid=rollback-data-loss]')!
    expect(warning.textContent).toContain('11.01 09:30')
    expect(warning.textContent).toContain('그 뒤에 들어온 데이터는 사라집니다')
    expect(confirmButton().disabled).toBe(true)
    const checkbox = warning.querySelector<HTMLInputElement>('input[type=checkbox]')!
    checkbox.click()
    await flushPromises()
    expect(confirmButton().disabled).toBe(false)
    confirmButton().click()
    await flushPromises()
    expect(rollbackBodies(fetchMock)).toEqual([{ targetVersion: 21, confirmDataLoss: true }])
  })

  it('시작하지 못하면 창을 닫지 않고 서버의 이유를 보여 준다', async () => {
    const fetchMock = fetchFor([versions()], () =>
      jsonResponse(409, { error: { code: 'ERR-DEP-18', message: '지금은 되돌릴 수 없습니다.' } }),
    )
    const wrapper = await mountSection(fetchMock)
    await wrapper.get('[data-testid=rollback-versions] tbody tr button').trigger('click')
    await flushPromises()
    confirmButton().click()
    await flushPromises()
    expect(document.body.textContent).toContain('지금은 되돌릴 수 없습니다.')
    expect(document.body.textContent).toContain('이 버전으로 되돌릴까요?')
  })

  it('진행 중인 롤백이 끝나면 다시 읽고 앱을 다시 불러오게 알린다', async () => {
    vi.useFakeTimers()
    const done = rollback({
      status: 'SUCCEEDED',
      step: 'SWITCH_ROUTE',
      finishedAt: '2026-11-03T10:03:00+09:00',
    })
    const fetchMock = fetchFor([
      versions({ rollback: rollback(), blockedReason: '이전 버전으로 되돌리는 중입니다.' }),
      versions({ currentImageName: IMAGE_A, rollback: done }),
    ])
    const wrapper = await mountSection(fetchMock)
    expect(wrapper.find('[data-testid=rollback-progress]').exists()).toBe(true)

    await vi.advanceTimersByTimeAsync(3_000)
    await flushPromises()
    expect(wrapper.emitted('changed')).toHaveLength(1)
    expect(wrapper.get('[data-testid=rollback-succeeded]').text()).toContain('11.03 10:03')
  })

  it('실패한 롤백은 사유를 보여 준다', async () => {
    const wrapper = await mountSection(
      fetchFor([
        versions({
          rollback: rollback({
            status: 'FAILED',
            error: '되돌릴 버전이 뜨지 못했습니다. 지금 공개 버전과 공개 DB는 그대로입니다.',
          }),
        }),
      ]),
    )
    expect(wrapper.get('[data-testid=rollback-failed]').text()).toContain(
      '되돌릴 버전이 뜨지 못했습니다',
    )
  })
})
