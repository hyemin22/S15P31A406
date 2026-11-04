// 확인용 배포 취소 · 빌드 로그 API를 부르는 테스트는 인증된 사용자 상태에서 검증합니다.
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

import type { DevDeployStatus } from '../api/deployment'
import type { ProjectDetail } from '../api/project'
import router from '../router'
import AppProgressDiagram from '../components/project/AppProgressDiagram.vue'

// 저장소를 만들고 확인용 배포까지 마친, 공개 요청 전인 앱
const PROJECT: ProjectDetail = {
  projectId: 3,
  name: '판매량 대시보드',
  domain: 'sales-dashboard',
  type: 'STATIC_WEBSITE',
  category: 'DASHBOARD',
  description: null,
  status: 'DEVELOPING',
  owner: { memberId: 11, name: '홍길동' },
  template: { templateId: 1, name: 'frontend' },
  dataSources: [],
  repoUrl: 'gscode/sales-dashboard',
  repoWebUrl: 'https://gitlab.example.com/gscode/sales-dashboard',
  repoCloneUrl: 'https://gitlab.example.com/gscode/sales-dashboard.git',
  serviceUrl: 'https://sales-dashboard.gscode.co.kr',
  devServiceUrl: 'https://sales-dashboard.dev.gscode.co.kr',
  deployImageName: null,
  developImageName: 'gscode/sales-dashboard@sha256:1',
  pendingPublishRequest: null,
  latestDevDeployment: null,
  latestReview: null,
  thumbnailUrl: null,
  favorite: false,
  thumbnailCaptureEnabled: false,
}

const REJECTED: ProjectDetail['latestReview'] = {
  publishRequestId: 7,
  status: 'REJECTED',
  reviewerComment: '개인정보가 보입니다',
  requestedAt: '2026-10-20T09:00:00+09:00',
  closedAt: '2026-10-21T14:30:00+09:00',
}

let mounted: VueWrapper | undefined

afterEach(() => {
  mounted?.unmount()
  mounted = undefined
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

const DEPLOYMENT_ID = '3-5f0c2a7e4b1d4a8e9a570d7f3c2b9e11'

function deployment(status: DevDeployStatus): ProjectDetail['latestDevDeployment'] {
  return { deploymentId: DEPLOYMENT_ID, status }
}

function jsonResponse(status: number, body: unknown) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

/** 확인용 배포 칸에서 [label]을 담은 버튼 */
function devButton(wrapper: ReturnType<typeof render>, label: string) {
  return step(wrapper, '확인용 배포')
    .findAll('button')
    .find((button) => button.text().includes(label))
}

/** 확인 창의 「배포 취소」를 누릅니다. */
async function confirmCancel(wrapper: ReturnType<typeof render>) {
  await devButton(wrapper, '취소')!.trigger('click')
  await flushPromises()
  const dialog = new DOMWrapper(document.body).get('[role="alertdialog"]')
  await dialog
    .findAll('button')
    .find((button) => button.text() === '배포 취소')!
    .trigger('click')
  await flushPromises()
  return dialog
}

function render(overrides: Partial<ProjectDetail>, showPrivate = true) {
  const wrapper = mount(AppProgressDiagram, {
    props: { project: { ...PROJECT, ...overrides }, showPrivate },
    global: { plugins: [router] },
    attachTo: document.body,
  })
  mounted = wrapper
  return wrapper
}

/** 공개 심사 칸의 「확인」 버튼 */
function reviewButton(wrapper: ReturnType<typeof render>) {
  return step(wrapper, '공개 심사')
    .findAll('button')
    .find((button) => button.text().includes('확인'))
}

/** 「확인」 버튼을 눌러 연 심사 의견 창 */
async function openReview(wrapper: ReturnType<typeof render>) {
  const button = reviewButton(wrapper)
  if (!button) throw new Error('「확인」 버튼이 없습니다.')
  await button.trigger('click')
  await flushPromises()
  return new DOMWrapper(document.body).get('[role="dialog"]')
}

/** 단계별 상태(data-state)를 순서대로 */
function states(wrapper: ReturnType<typeof render>) {
  return wrapper.findAll('li').map((li) => li.attributes('data-state'))
}

function step(wrapper: ReturnType<typeof render>, label: string) {
  const li = wrapper.findAll('li').find((item) => item.text().includes(label))
  if (!li) throw new Error(`${label} 단계가 없습니다.`)
  return li
}

function currentStep(wrapper: ReturnType<typeof render>) {
  return wrapper.find('li[aria-current="step"]').text()
}

describe('AppProgressDiagram', () => {
  it('개발 › 확인용 배포 › 공개 심사 › 정식 운영 네 단계를 그린다', () => {
    const wrapper = render({})

    expect(wrapper.findAll('li').map((li) => li.find('.progress__label').text())).toEqual([
      '개발',
      '확인용 배포',
      '공개 심사',
      '정식 운영',
    ])
  })

  it('저장소 연결 전이면 개발이 지금 단계이고 나머지는 아직이다', () => {
    const wrapper = render({ repoUrl: null, repoWebUrl: null, developImageName: null })

    expect(states(wrapper)).toEqual(['current', 'todo', 'todo', 'todo'])
    expect(step(wrapper, '개발').text()).toContain('저장소 연결 전')
    expect(currentStep(wrapper)).toContain('개발')
  })

  it('저장소만 있으면 확인용 배포가 지금 단계다', () => {
    const wrapper = render({ developImageName: null })

    expect(states(wrapper)).toEqual(['done', 'current', 'todo', 'todo'])
    expect(step(wrapper, '확인용 배포').text()).toContain('확인용 배포 전')
  })

  it('확인용 배포를 마치면 확인용 주소를 「열기」 버튼으로 담고 공개 심사가 지금 단계다', () => {
    const wrapper = render({})

    expect(states(wrapper)).toEqual(['done', 'done', 'current', 'todo'])
    const devStep = step(wrapper, '확인용 배포')
    const devLink = devStep.find('a[href="https://sales-dashboard.dev.gscode.co.kr"]')
    expect(devLink.attributes('target')).toBe('_blank')
    expect(devLink.attributes('rel')).toBe('noopener noreferrer')
    expect(devLink.text()).toContain('열기')
    expect(devLink.find('.sr-only').text()).toBe('확인용 주소 (새 탭에서 열림)')
    // 버튼 앞에 「확인용 주소」 같은 이름표를 따로 두지 않습니다.
    expect(devStep.text().replace(devLink.text(), '')).not.toContain('확인용 주소')
    // 좁은 칸에서 여러 줄로 꺾이지 않도록 주소 글자는 쓰지 않습니다.
    expect(devStep.text()).not.toContain('sales-dashboard.dev.gscode.co.kr')
    expect(step(wrapper, '공개 심사').text()).toContain('공개 요청 전')
    expect(step(wrapper, '정식 운영').text()).toContain('공개 전')
  })

  it('http · https가 아닌 주소에는 「열기」 버튼을 두지 않는다', () => {
    const wrapper = render({ devServiceUrl: 'javascript:alert(1)' })

    expect(step(wrapper, '확인용 배포').find('a').exists()).toBe(false)
  })

  it('담당 현업자 · 관리자가 아니면 확인용 주소와 승인자 의견을 보여 주지 않는다', () => {
    const wrapper = render({ latestReview: REJECTED }, false)

    expect(wrapper.find('a[href="https://sales-dashboard.dev.gscode.co.kr"]').exists()).toBe(false)
    expect(wrapper.text()).toContain('반려')
    expect(wrapper.text()).not.toContain('개인정보가 보입니다')
    expect(reviewButton(wrapper)).toBeUndefined()
  })

  it('심사 중이면 공개 심사가 지금 단계이고 요청 일시를 보여 준다', () => {
    const wrapper = render({
      pendingPublishRequest: {
        publishRequestId: 8,
        requesterId: 11,
        requestedAt: '2026-10-22T10:05:00+09:00',
      },
      latestReview: REJECTED,
    })

    expect(states(wrapper)).toEqual(['done', 'done', 'current', 'todo'])
    const review = step(wrapper, '공개 심사').text()
    expect(review).toContain('심사 중')
    expect(review).toContain('10.22 10:05 요청')
    expect(review).not.toContain('반려')
  })

  it('반려되면 공개 심사에 결과 · 판정 일시와 의견 「확인」 버튼을 둔다', () => {
    const wrapper = render({ latestReview: REJECTED })

    expect(states(wrapper)).toEqual(['done', 'done', 'failed', 'todo'])
    const review = step(wrapper, '공개 심사').text()
    expect(review).toContain('반려 · 10.21 14:30')
    // 의견 전문은 칸에 쓰지 않고 「확인」 버튼으로 창을 열어 봅니다.
    expect(review).not.toContain('개인정보가 보입니다')
    const button = reviewButton(wrapper)
    expect(button?.classes()).toContain('x-button--small')
    expect(button?.find('.sr-only').text()).toBe('심사 의견')
    expect(button?.attributes('aria-haspopup')).toBe('dialog')
    expect(currentStep(wrapper)).toContain('공개 심사')
  })

  it.each([
    ['CHANGE_REQUIRED', '보완 요청'],
    ['REJECTED', '반려'],
    ['APPROVED', '승인'],
  ] as const)(
    '%s 의견은 「확인」을 누르면 창에 결과 · 결정 일시 · 의견 전문을 보여 준다',
    async (status, result) => {
      const comment =
        '원본 데이터를 다운로드 받을 수 있는 기능을 추가해주세요.\n엑셀 형식이면 좋겠습니다.'
      const wrapper = render({
        latestReview: { ...REJECTED, status, reviewerComment: comment },
      })

      const dialog = await openReview(wrapper)
      expect(dialog.get('h2').text()).toBe('공개 심사 의견')
      const details = dialog.findAll('dd').map((dd) => dd.text())
      expect(details).toEqual([result, '10.21 14:30', comment])
      expect(dialog.findAll('dd')[2]?.classes()).toContain('review__comment')
      // 대시보드에서 연 창과 같이 공개 요청 현황 화면으로 가는 링크를 둡니다.
      expect(dialog.get('a[href="/publish-requests/7"]').text()).toBe('공개 요청 자세히 보기')

      const close = dialog.findAll('button').find((button) => button.text() === '닫기')
      await close?.trigger('click')
      await flushPromises()
      expect(document.body.querySelector('[role="dialog"]')).toBeNull()
    },
  )

  it('판정 일시가 없으면 창에 결정 일시 줄을 두지 않는다', async () => {
    const wrapper = render({ latestReview: { ...REJECTED, closedAt: null } })

    const dialog = await openReview(wrapper)
    expect(dialog.findAll('dt').map((dt) => dt.text())).toEqual(['결과', '의견'])
  })

  it('승인자 의견이 없으면 「확인」 버튼을 두지 않는다', () => {
    const wrapper = render({ latestReview: { ...REJECTED, reviewerComment: null } })

    expect(step(wrapper, '공개 심사').text()).toContain('반려 · 10.21 14:30')
    expect(reviewButton(wrapper)).toBeUndefined()
  })

  it('보완 요청도 공개 심사에서 막힌 단계로 그린다', () => {
    const wrapper = render({ latestReview: { ...REJECTED, status: 'CHANGE_REQUIRED' } })

    expect(states(wrapper)[2]).toBe('failed')
    expect(step(wrapper, '공개 심사').text()).toContain('보완 요청')
  })

  it('보완 요청을 받으면 공개 심사에서 개발로 돌아가는 화살표와 읽기용 문장을 둔다', () => {
    const wrapper = render({ latestReview: { ...REJECTED, status: 'CHANGE_REQUIRED' } }, false)

    const arrow = wrapper.find('[data-testid="sent-back-arrow"]')
    expect(arrow.exists()).toBe(true)
    expect(arrow.attributes('aria-hidden')).toBe('true')
    expect(arrow.text()).toContain('보완 후 다시 요청')
    const review = step(wrapper, '공개 심사')
    expect(review.text()).toContain('개발로 돌아감')
    expect(review.find('.sr-only').text()).toBe('보완 요청으로 개발 단계로 돌아갔습니다.')
  })

  it.each([
    ['반려', { latestReview: REJECTED }],
    ['승인', { latestReview: { ...REJECTED, status: 'APPROVED' as const } }],
    ['심사 전', {}],
    [
      '보완 요청 뒤 다시 심사 중',
      {
        latestReview: { ...REJECTED, status: 'CHANGE_REQUIRED' as const },
        pendingPublishRequest: {
          publishRequestId: 8,
          requesterId: 11,
          requestedAt: '2026-10-22T10:05:00+09:00',
        },
      },
    ],
  ])('%s이면 개발로 돌아가는 화살표를 두지 않는다', (_, overrides: Partial<ProjectDetail>) => {
    const wrapper = render(overrides)

    expect(wrapper.find('[data-testid="sent-back-arrow"]').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('개발로 돌아감')
    expect(wrapper.text()).not.toContain('개발 단계로 돌아갔습니다')
  })

  it('운영 중이면 모든 단계를 마치고 서비스 주소를 담는다', () => {
    const wrapper = render({
      status: 'OPERATING',
      deployImageName: PROJECT.developImageName,
      latestReview: { ...REJECTED, status: 'APPROVED', reviewerComment: null },
    })

    expect(states(wrapper)).toEqual(['done', 'done', 'done', 'done'])
    const operate = step(wrapper, '정식 운영')
    expect(operate.text()).toContain('운영 중')
    const serviceLink = operate.find('a[href="https://sales-dashboard.gscode.co.kr"]')
    expect(serviceLink.text()).toContain('열기')
    expect(serviceLink.find('.sr-only').text()).toBe('서비스 주소 (새 탭에서 열림)')
    expect(operate.text().replace(serviceLink.text(), '')).not.toContain('서비스 주소')
    expect(operate.text()).not.toContain('sales-dashboard.gscode.co.kr')
    expect(currentStep(wrapper)).toContain('정식 운영')
  })

  it('운영 중인 앱의 업데이트가 반려돼도 운영은 그대로 두고 최근 심사 결과를 보여 준다', () => {
    const wrapper = render({ status: 'OPERATING', latestReview: REJECTED })

    expect(states(wrapper)).toEqual(['done', 'done', 'done', 'done'])
    expect(step(wrapper, '공개 심사').text()).toContain('최근 심사: 반려')
  })

  it('운영 중인 앱의 업데이트 심사 중이면 공개 심사가 지금 단계이고 운영은 계속된다', () => {
    const wrapper = render({
      status: 'OPERATING',
      pendingPublishRequest: {
        publishRequestId: 8,
        requesterId: 11,
        requestedAt: '2026-10-22T10:05:00+09:00',
      },
    })

    expect(states(wrapper)).toEqual(['done', 'done', 'current', 'done'])
    expect(step(wrapper, '공개 심사').text()).toContain('업데이트 심사 중')
    expect(step(wrapper, '정식 운영').text()).toContain('운영 중 · 새 버전 심사 중')
  })

  it.each(['STOPPED', 'ARCHIVED'] as const)(
    '비공개(%s)되면 진행도가 확인용 배포까지로 돌아가고 정식 운영에 비공개됨을 표시한다',
    (status) => {
      const wrapper = render({
        status,
        deployImageName: PROJECT.developImageName,
        latestReview: { ...REJECTED, status: 'APPROVED' },
      })

      expect(states(wrapper)).toEqual(['done', 'done', 'todo', 'paused'])
      expect(step(wrapper, '정식 운영').text()).toContain('비공개됨')
      expect(wrapper.find('a[href="https://sales-dashboard.gscode.co.kr"]').exists()).toBe(false)
      expect(currentStep(wrapper)).toContain('확인용 배포')
      expect(wrapper.text()).not.toContain('폐기됨')
    },
  )

  it('폐기된 앱은 다이어그램 전체를 흐리게 하고 가운데에 폐기됨을 겹쳐 보여 준다', () => {
    const wrapper = render({ status: 'DISPOSED' })

    const list = wrapper.find('ol')
    expect(list.classes()).toContain('progress__list--disposed')
    expect(list.attributes('aria-hidden')).toBe('true')
    expect(wrapper.find('[role="status"]').text()).toBe('폐기됨')
    expect(states(wrapper)).toEqual(['done', 'done', 'todo', 'paused'])
  })

  it('폐기되지 않은 앱은 흐리게 하지 않는다', () => {
    const wrapper = render({})

    expect(wrapper.find('ol').classes()).not.toContain('progress__list--disposed')
    expect(wrapper.find('[role="status"]').exists()).toBe(false)
  })
  describe('최근 확인용 배포 상태', () => {
    it('빌드 중이면 돌아가는 아이콘과 「빌드 중」을 보여 주고 그 칸이 지금 단계다', () => {
      const wrapper = render({ latestDevDeployment: deployment('BUILDING') })

      expect(states(wrapper)).toEqual(['done', 'running', 'todo', 'todo'])
      const devStep = step(wrapper, '확인용 배포')
      expect(devStep.find('[role="status"]').text()).toBe('빌드 중')
      expect(devStep.find('.x-icon--spin').exists()).toBe(true)
      expect(currentStep(wrapper)).toContain('확인용 배포')
      // 이전 버전은 확인용 주소에 그대로 떠 있으므로 「열기」를 둡니다.
      expect(devStep.find('a[href="https://sales-dashboard.dev.gscode.co.kr"]').exists()).toBe(true)
      expect(devButton(wrapper, '취소')).toBeDefined()
      expect(devButton(wrapper, '오류')).toBeUndefined()
    })

    it('반영 중이면 돌아가는 아이콘과 「확인용 주소에 반영 중」을 보여 주고 취소 버튼은 없다', () => {
      const wrapper = render({ latestDevDeployment: deployment('DEPLOYING') })

      expect(states(wrapper)).toEqual(['done', 'running', 'todo', 'todo'])
      const devStep = step(wrapper, '확인용 배포')
      expect(devStep.text()).toContain('확인용 주소에 반영 중')
      expect(devStep.find('.x-icon--spin').exists()).toBe(true)
      expect(devButton(wrapper, '취소')).toBeUndefined()
    })

    it('성공하면 체크와 「열기」를 보여 준다', () => {
      const wrapper = render({ latestDevDeployment: deployment('SUCCEEDED') })

      expect(states(wrapper)).toEqual(['done', 'done', 'current', 'todo'])
      const devStep = step(wrapper, '확인용 배포')
      expect(devStep.text()).toContain('확인용 배포 완료')
      expect(devStep.find('a').text()).toContain('열기')
      expect(devButton(wrapper, '오류')).toBeUndefined()
    })

    it('실패하면 X를 보여 주고 「열기」 자리에 「오류」를 둔다', () => {
      const wrapper = render({ latestDevDeployment: deployment('FAILED') })

      expect(states(wrapper)).toEqual(['done', 'failed', 'todo', 'todo'])
      const devStep = step(wrapper, '확인용 배포')
      expect(devStep.text()).toContain('확인용 배포 실패')
      expect(devStep.find('a').exists()).toBe(false)
      expect(devButton(wrapper, '오류')?.find('.sr-only').text()).toBe('빌드 로그 보기')
      expect(currentStep(wrapper)).toContain('확인용 배포')
    })

    it('담당 현업자 · 관리자가 아니면 「오류」 · 「취소」를 두지 않는다', () => {
      const failed = render({ latestDevDeployment: deployment('FAILED') }, false)
      expect(devButton(failed, '오류')).toBeUndefined()
      failed.unmount()
      const building = render({ latestDevDeployment: deployment('BUILDING') }, false)
      expect(devButton(building, '취소')).toBeUndefined()
    })

    it('취소했으면 경고 아이콘과 「취소됨」을 보여 주고, 이전 버전이 떠 있으면 「열기」와 공개 심사 차례를 그대로 둔다', () => {
      const deployed = render({ latestDevDeployment: deployment('CANCELED') })
      expect(states(deployed)).toEqual(['done', 'canceled', 'current', 'todo'])
      const devStep = step(deployed, '확인용 배포')
      const circle = devStep.get('span.progress__mark')
      expect(circle.attributes('aria-hidden')).toBe('true')
      expect(circle.classes()).toContain('progress__mark--canceled')
      expect(circle.find('[data-icon="alert-triangle"]').exists()).toBe(true)
      expect(devStep.find('[role="status"]').text()).toBe('확인용 배포 취소됨')
      expect(devStep.find('a[href="https://sales-dashboard.dev.gscode.co.kr"]').exists()).toBe(true)
      expect(devButton(deployed, '취소')).toBeUndefined()
      expect(devButton(deployed, '오류')).toBeUndefined()
      expect(currentStep(deployed)).toContain('공개 심사')
      deployed.unmount()

      const notDeployed = render({
        developImageName: null,
        latestDevDeployment: deployment('CANCELED'),
      })
      expect(states(notDeployed)).toEqual(['done', 'canceled', 'todo', 'todo'])
      expect(step(notDeployed, '확인용 배포').find('a').exists()).toBe(false)
      expect(currentStep(notDeployed)).toContain('확인용 배포')
    })

    it('비공개된 앱도 취소된 확인용 배포를 경고로 보여 준다', () => {
      const wrapper = render({ status: 'STOPPED', latestDevDeployment: deployment('CANCELED') })

      expect(states(wrapper)).toEqual(['done', 'canceled', 'todo', 'paused'])
      expect(currentStep(wrapper)).toContain('확인용 배포')
    })

    it('「오류」를 누르면 빌드 로그 창을 연다', async () => {
      const fetchMock = vi.fn<typeof fetch>(async () =>
        jsonResponse(200, {
          data: { deploymentId: DEPLOYMENT_ID, buildNumber: 4, log: 'npm ERR!', truncated: false },
        }),
      )
      vi.stubGlobal('fetch', fetchMock)
      const wrapper = render({ latestDevDeployment: deployment('FAILED') })

      await devButton(wrapper, '오류')!.trigger('click')
      await flushPromises()
      expect(String(fetchMock.mock.calls[0]![0])).toBe(`/api/v1/deployments/${DEPLOYMENT_ID}/logs`)
      const dialog = new DOMWrapper(document.body).get('[role="dialog"]')
      expect(dialog.text()).toContain('빌드 로그')
      expect(dialog.get('pre').text()).toBe('npm ERR!')
    })

    it('빌드가 끝난 확인용 배포에만 「보안 검사」를 두고, 담당 현업자 · 관리자에게만 보여 준다', () => {
      for (const status of ['DEPLOYING', 'SUCCEEDED', 'FAILED'] as const) {
        const wrapper = render({ latestDevDeployment: deployment(status) })
        expect(devButton(wrapper, '보안 검사')).toBeDefined()
        wrapper.unmount()
      }
      for (const status of ['BUILDING', 'CANCELED'] as const) {
        const wrapper = render({ latestDevDeployment: deployment(status) })
        expect(devButton(wrapper, '보안 검사')).toBeUndefined()
        wrapper.unmount()
      }
      const other = render({ latestDevDeployment: deployment('SUCCEEDED') }, false)
      expect(devButton(other, '보안 검사')).toBeUndefined()
    })

    it('「보안 검사」를 누르면 확인용 배포의 보안 검사 결과 창을 연다', async () => {
      const fetchMock = vi.fn<typeof fetch>(async () =>
        jsonResponse(200, {
          data: { deploymentId: DEPLOYMENT_ID, buildNumber: 4, state: 'NOT_RUN', result: null },
        }),
      )
      vi.stubGlobal('fetch', fetchMock)
      const wrapper = render({ latestDevDeployment: deployment('FAILED') })

      await devButton(wrapper, '보안 검사')!.trigger('click')
      await flushPromises()
      expect(String(fetchMock.mock.calls[0]![0])).toBe(
        `/api/v1/deployments/${DEPLOYMENT_ID}/security-scan`,
      )
      const dialog = new DOMWrapper(document.body).get('[role="dialog"]')
      expect(dialog.text()).toContain('보안 검사(Trivy)')
      expect(dialog.text()).toContain('보안 검사를 하지 않았습니다')
    })

    it('「취소」를 누르고 확인하면 배포를 취소하고 다시 불러오게 알린다', async () => {
      const fetchMock = vi.fn<typeof fetch>(async () =>
        jsonResponse(200, { data: { deploymentId: DEPLOYMENT_ID, status: 'CANCELED' } }),
      )
      vi.stubGlobal('fetch', fetchMock)
      const wrapper = render({ latestDevDeployment: deployment('BUILDING') })

      await confirmCancel(wrapper)

      expect(fetchMock).toHaveBeenCalledTimes(1)
      const [url, init] = fetchMock.mock.calls[0]!
      expect(String(url)).toBe(`/api/v1/deployments/${DEPLOYMENT_ID}/cancel`)
      expect(init?.method).toBe('POST')
      expect(wrapper.emitted('changed')).toHaveLength(1)
      expect(document.querySelector('[role="alertdialog"]')).toBeNull()
    })

    it('그 사이 반영 중으로 넘어가 취소할 수 없으면 이유를 보여 주고 다시 불러오게 알린다', async () => {
      vi.stubGlobal(
        'fetch',
        vi.fn<typeof fetch>(async () =>
          jsonResponse(409, {
            error: {
              code: 'ERR-DEP-12',
              message: '이미 확인용 주소에 반영 중이라 취소할 수 없습니다.',
            },
          }),
        ),
      )
      const wrapper = render({ latestDevDeployment: deployment('BUILDING') })

      const dialog = await confirmCancel(wrapper)

      expect(dialog.get('[role="alert"]').text()).toBe(
        '이미 확인용 주소에 반영 중이라 취소할 수 없습니다.',
      )
      expect(wrapper.emitted('changed')).toHaveLength(1)
    })
  })

  it('앱 DB 공개 전환 중이면 공개 심사를 진행 중으로, 실패하면 「승인되었으나 … 실패로 거부됨」으로 보여 준다', () => {
    const promoting = render({
      latestReview: {
        ...REJECTED,
        status: 'PROMOTING',
        reviewerComment: null,
        promotionStep: 'MIGRATE',
      },
    })
    expect(step(promoting, '공개 심사').text()).toContain('승인됨 · 공개 전환 중')
    promoting.unmount()

    const failed = render({
      latestReview: {
        ...REJECTED,
        status: 'PROMOTION_FAILED',
        reviewerComment: null,
        promotionStep: 'RESTART',
      },
    })
    expect(step(failed, '공개 심사').text()).toContain(
      '승인되었으나 새 버전 기동 실패로 거부됨 · 10.21 14:30',
    )
    expect(step(failed, '공개 심사').text()).toContain('확인용 배포는 그대로입니다')
  })
})
