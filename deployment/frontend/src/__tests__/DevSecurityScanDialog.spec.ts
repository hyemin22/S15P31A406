// 확인용 배포 보안 검사(DEP-17) 창 테스트입니다. 인증된 담당 현업자 상태에서 검증합니다.
vi.mock('@/auth/runtime', () => ({
  getSession: () => ({
    ensure: async () => {},
    getAccessToken: () => 'test-access-token',
    invalidate: vi.fn<() => void>(),
    info: { value: { memberId: '11', roles: ['DEVELOPER'] } },
  }),
}))

import { afterEach, describe, expect, it, vi } from 'vitest'
import { DOMWrapper, flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { h } from 'vue'

import type { TrivyResult } from '../api/approval'
import type { DevSecurityScan } from '../api/securityScan'
import DevSecurityScanDialog from '../components/project/DevSecurityScanDialog.vue'

const DEPLOYMENT_ID = '3-5f0c2a7e4b1d4a8e9a570d7f3c2b9e11'
const SCAN_URL = `/api/v1/deployments/${DEPLOYMENT_ID}/security-scan`

const FAIL_RESULT: TrivyResult = {
  status: 'FAIL',
  scanId: null,
  scannedAt: '2026-11-05T10:00:00+09:00',
  trivyVersion: '0.76.1',
  dbUpdatedAt: '2026-11-05T00:00:00+09:00',
  summary: { CRITICAL: 0, HIGH: 1, MEDIUM: 1, LOW: 3, UNKNOWN: 0 },
  findings: [
    {
      id: 'CVE-2026-0002',
      severity: 'MEDIUM',
      target: 'frontend/package-lock.json',
      package: 'other-lib',
      installedVersion: '2.0.0',
      fixedVersion: null,
      title: '경고 취약점',
      blocking: false,
    },
    {
      id: 'CVE-2026-0001',
      severity: 'HIGH',
      target: 'frontend/package-lock.json',
      package: 'example-lib',
      installedVersion: '1.2.0',
      fixedVersion: '1.2.5',
      title: '원격 코드 실행',
      blocking: true,
    },
  ],
  buildUrl: null,
  error: null,
}

function scan(overrides: Partial<DevSecurityScan>): DevSecurityScan {
  return { deploymentId: DEPLOYMENT_ID, buildNumber: 7, state: 'DONE', result: null, ...overrides }
}

let mounted: VueWrapper | undefined

afterEach(() => {
  mounted?.unmount()
  mounted = undefined
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

function json(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

async function open(...responses: Response[]) {
  const fetchMock = vi.fn<typeof fetch>(async (input) => {
    if (String(input) !== SCAN_URL) throw new Error(`예상하지 못한 호출: ${input}`)
    const next = responses.shift()
    if (!next) throw new Error('응답이 더 없습니다.')
    return next
  })
  vi.stubGlobal('fetch', fetchMock)
  mounted = mount(DevSecurityScanDialog, {
    props: { deploymentId: DEPLOYMENT_ID },
    slots: { trigger: () => h('button', { type: 'button' }, '보안 검사') },
    attachTo: document.body,
  })
  await mounted.get('button').trigger('click')
  await flushPromises()
  return { dialog: () => new DOMWrapper(document.body).get('[role="dialog"]'), fetchMock }
}

function buttonIn(dialog: Pick<DOMWrapper<Element>, 'findAll'>, label: string) {
  const button = dialog.findAll('button').find((item) => item.text().includes(label))
  if (!button) throw new Error(`${label} 버튼이 없습니다.`)
  return button
}

describe('DevSecurityScanDialog', () => {
  it('실패 기준 취약점이 있으면 배포가 실패한 이유와 고칠 버전을 보여 주고 표 맨 위에 둔다', async () => {
    const { dialog } = await open(json({ data: scan({ result: FAIL_RESULT }) }))

    expect(dialog().text()).toContain('실패 기준 해당')
    const notice = dialog().get('[data-testid="dev-scan-blocking-notice"]')
    expect(notice.text()).toContain('실패 기준에 해당하는 취약점 1건')
    expect(notice.text()).toContain('확인용 배포가 실패했습니다')
    const rows = dialog().findAll('tbody tr')
    expect(rows).toHaveLength(2)
    expect(rows[0]!.text()).toContain('CVE-2026-0001')
    expect(rows[0]!.text()).toContain('실패 기준')
    expect(rows[0]!.text()).toContain('1.2.0 → 1.2.5')
    expect(rows[1]!.text()).toContain('고칠 버전 없음')
    // 받은 2건보다 전체(5건)가 많으면 나머지는 건수로만 압니다.
    expect(dialog().text()).toContain('전체 5건 중 심각도 순으로 2건만 보여 줍니다.')
    expect(dialog().text()).toContain('0.76.1')
  })

  it('경고만 있으면 배포를 막지 않는다고 알리고, 취약점이 없으면 없다고 알린다', async () => {
    const warn = await open(
      json({
        data: scan({
          result: { ...FAIL_RESULT, status: 'WARN', findings: [FAIL_RESULT.findings[0]!] },
        }),
      }),
    )
    expect(warn.dialog().text()).toContain('배포를 막지 않는 경고')
    expect(warn.dialog().find('[data-testid="dev-scan-blocking-notice"]').exists()).toBe(false)
    mounted?.unmount()
    document.body.innerHTML = ''

    const pass = await open(
      json({
        data: scan({ result: { ...FAIL_RESULT, status: 'PASS', summary: {}, findings: [] } }),
      }),
    )
    expect(pass.dialog().text()).toContain('취약점 없음')
    expect(pass.dialog().text()).toContain('알려진 취약점이 없습니다.')
    expect(pass.dialog().find('table').exists()).toBe(false)
  })

  it('검사하지 못했으면 이유를 보여 주고 코드 문제가 아니라고 알린다', async () => {
    const { dialog } = await open(
      json({
        data: scan({
          result: {
            ...FAIL_RESULT,
            status: 'ERROR',
            summary: {},
            findings: [],
            error: '취약점 DB를 받지 못했습니다.',
          },
        }),
      }),
    )
    expect(dialog().text()).toContain('검사하지 못함')
    expect(dialog().text()).toContain('취약점 DB를 받지 못했습니다.')
    expect(dialog().text()).toContain('앱 코드 문제가 아닙니다')
  })

  it('빌드 중이면 기다리라고 알리고 「새로 고침」으로 다시 받는다', async () => {
    const { dialog, fetchMock } = await open(
      json({ data: scan({ state: 'RUNNING' }) }),
      json({
        data: scan({ result: { ...FAIL_RESULT, status: 'PASS', summary: {}, findings: [] } }),
      }),
    )
    expect(dialog().text()).toContain('검사 중')
    expect(dialog().text()).toContain('아직 빌드 중입니다')

    await buttonIn(dialog(), '새로 고침').trigger('click')
    await flushPromises()
    expect(fetchMock).toHaveBeenCalledTimes(2)
    expect(dialog().text()).toContain('알려진 취약점이 없습니다.')
    expect(
      dialog()
        .findAll('button')
        .some((b) => b.text().includes('새로 고침')),
    ).toBe(false)
  })

  it('보안 검사를 하지 않았거나 결과를 찾지 못하면 다시 배포하라고 알린다', async () => {
    const notRun = await open(json({ data: scan({ state: 'NOT_RUN' }) }))
    expect(notRun.dialog().text()).toContain('보안 검사를 하지 않았습니다')
    mounted?.unmount()
    document.body.innerHTML = ''

    const unavailable = await open(json({ data: scan({ state: 'UNAVAILABLE' }) }))
    expect(unavailable.dialog().text()).toContain('결과를 찾지 못했습니다')
    expect(unavailable.dialog().text()).toContain('다시 배포하면 결과를 볼 수 있습니다')
  })

  it('불러오지 못하면 서버 메시지와 「다시 시도」를 보여 준다', async () => {
    const { dialog } = await open(
      json(
        { error: { code: 'ERR-COMMON-03', message: '요청한 자원에 대한 접근 권한이 없습니다.' } },
        403,
      ),
      json({ data: scan({ state: 'NOT_RUN' }) }),
    )
    expect(dialog().get('[role="alert"]').text()).toBe('요청한 자원에 대한 접근 권한이 없습니다.')

    await buttonIn(dialog(), '다시 시도').trigger('click')
    await flushPromises()
    expect(dialog().text()).toContain('보안 검사를 하지 않았습니다')
  })
})
