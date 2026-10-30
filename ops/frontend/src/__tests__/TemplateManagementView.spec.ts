import { afterEach, describe, expect, it, vi } from 'vitest'
import { DOMWrapper, enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import TemplateManagementView from '@/views/TemplateManagementView.vue'
import type { AdminTemplate } from '@/api/template'

// 표준 템플릿 관리(S15P31A406-358). API는 Gateway가 배포 플랫폼 백엔드로 보내는 같은 출처 경로입니다.
// 로그인 확인이 꺼진 로컬 모드(VITE_AUTH_BASE_URL 없음)라 요청에 토큰을 붙이지 않습니다.

const FRONTEND: AdminTemplate = {
  templateId: 1,
  name: 'frontend',
  description: '차트·표 조회 화면',
  repoUrl: 'https://lab.ssafy.com/gscode/template-dashboard',
  status: 'ACTIVE',
  appType: 'STATIC_WEBSITE',
  appCount: 12,
  updatedAt: '2026-10-20T10:00:00+09:00',
}
const FULLSTACK: AdminTemplate = {
  templateId: 2,
  name: 'fullstack',
  description: null,
  repoUrl: 'https://lab.ssafy.com/gscode/template-fullstack',
  status: 'ACTIVE',
  appType: 'FE_BE',
  appCount: 0,
  updatedAt: '2026-10-21T10:00:00+09:00',
}
const LEGACY: AdminTemplate = {
  templateId: 3,
  name: 'legacy',
  description: null,
  repoUrl: 'gscode/legacy',
  status: 'DEPRECATED',
  appType: null,
  appCount: 1,
  updatedAt: '2026-09-01T10:00:00+09:00',
}

function errorResponse(
  status: number,
  code: string,
  message: string,
  fields?: { field: string; reason: string }[],
): Response {
  return Response.json({ error: { code, message, traceId: 'trace-1', fields } }, { status })
}

/** 응답을 차례로 돌려줍니다. 첫 응답은 템플릿 목록(TMPL-04)입니다. */
function fetchSequence(...responses: Response[]) {
  const mock = vi.fn<typeof fetch>()
  responses.forEach((response) => mock.mockResolvedValueOnce(response))
  return mock
}

async function mountView(fetchMock: ReturnType<typeof fetchSequence>) {
  vi.stubGlobal('fetch', fetchMock)
  const wrapper = mount(TemplateManagementView, { attachTo: document.body })
  await flushPromises()
  return wrapper
}

/** 대화상자는 body로 옮겨 그려지므로 document에서 찾습니다. */
function inBody(selector: string): DOMWrapper<HTMLElement> {
  const element = document.body.querySelector<HTMLElement>(selector)
  if (!element) throw new Error(`${selector}가 없습니다.`)
  return new DOMWrapper(element)
}

function buttonInBody(text: string, container = 'body'): DOMWrapper<HTMLElement> {
  const button = [...document.querySelectorAll<HTMLElement>(`${container} button`)].find(
    (element) => element.textContent?.trim() === text,
  )
  if (!button) throw new Error(`${text} 버튼이 없습니다.`)
  return new DOMWrapper(button)
}

/** 상태는 x-radio-field의 라디오이므로 라벨 글자로 찾습니다. */
function radioInBody(text: string): DOMWrapper<HTMLInputElement> {
  const radio = [...document.body.querySelectorAll<HTMLInputElement>('input[type="radio"]')].find(
    (element) => element.closest('label')?.textContent?.trim() === text,
  )
  if (!radio) throw new Error(`${text} 라디오가 없습니다.`)
  return new DOMWrapper(radio)
}

async function openEdit(wrapper: Awaited<ReturnType<typeof mountView>>, name: string) {
  await wrapper.get(`button[aria-label="${name} 수정"]`).trigger('click')
  await flushPromises()
}

function requestBody(fetchMock: ReturnType<typeof fetchSequence>, call: number): unknown {
  return JSON.parse(String(fetchMock.mock.calls[call]?.[1]?.body))
}

enableAutoUnmount(afterEach)
afterEach(() => vi.unstubAllGlobals())

describe('TemplateManagementView', () => {
  it('지원 종료를 포함한 템플릿의 앱 타입 · 저장소 · 상태 · 사용 앱 수를 보여 준다', async () => {
    const fetchMock = fetchSequence(Response.json({ data: [FRONTEND, FULLSTACK, LEGACY] }))
    const wrapper = await mountView(fetchMock)

    expect(wrapper.find('h2').text()).toBe('템플릿 관리')
    expect(fetchMock).toHaveBeenCalledWith('/api/v1/admin/templates', expect.anything())
    const rows = wrapper.findAll('tbody tr')
    expect(
      rows.map((row) =>
        row
          .findAll('td')
          .map((cell) => cell.text())
          .slice(0, 6),
      ),
    ).toEqual([
      [
        'frontend차트·표 조회 화면',
        '정적 앱',
        'https://lab.ssafy.com/gscode/template-dashboard (새 탭에서 열림)',
        '지원 중',
        '12개',
        '2026.10.20',
      ],
      [
        'fullstack',
        '프론트 + 백엔드',
        'https://lab.ssafy.com/gscode/template-fullstack (새 탭에서 열림)',
        '지원 중',
        '0개',
        '2026.10.21',
      ],
      ['legacy', '대응 없음', 'gscode/legacy', '지원 종료', '1개', '2026.09.01'],
    ])
    expect(rows[0]!.get('a').attributes('target')).toBe('_blank')
    // 예전 값(경로)은 링크로 만들지 않습니다.
    expect(rows[2]!.find('a').exists()).toBe(false)
    // 추가 · 삭제는 화면에 두지 않고 안내만 합니다.
    expect(wrapper.text()).toContain('템플릿 추가 · 삭제와 이름 변경은 이 화면에서 할 수 없습니다.')
    expect(wrapper.findAll('button').some((button) => button.text().includes('추가'))).toBe(false)
  })

  it('목록을 불러오지 못하면 상태 코드에 맞는 안내를 보여 준다', async () => {
    const wrapper = await mountView(
      fetchSequence(errorResponse(403, 'ERR-COMMON-03', '접근 권한이 없습니다.')),
    )

    expect(wrapper.get('[role="alert"]').text()).toBe('권한이 없습니다.')
    expect(wrapper.find('table').exists()).toBe(false)
  })

  it('수정 대화상자는 이름을 읽기 전용으로 두고 고친 설명 · 저장소를 보낸 뒤 목록을 다시 불러온다', async () => {
    const saved = {
      ...FRONTEND,
      description: '조회 화면',
      repoUrl: 'https://lab.ssafy.com/gscode/v2',
    }
    const fetchMock = fetchSequence(
      Response.json({ data: [FRONTEND, FULLSTACK] }),
      Response.json({ data: saved }),
      Response.json({ data: [saved, FULLSTACK] }),
    )
    const wrapper = await mountView(fetchMock)
    await openEdit(wrapper, 'frontend')

    expect(document.body.querySelector('#template-form input[id*="name"]')).toBeNull()
    expect(inBody('#template-form').text()).toContain('바꿀 수 없습니다')
    expect((inBody('[name="repoUrl"]').element as HTMLInputElement).value).toBe(FRONTEND.repoUrl)
    await inBody('[name="repoUrl"]').setValue(' https://lab.ssafy.com/gscode/v2 ')
    await inBody('[name="description"]').setValue('  조회 화면 ')
    await buttonInBody('저장').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenNthCalledWith(
      2,
      '/api/v1/admin/templates/1',
      expect.objectContaining({ method: 'PUT' }),
    )
    expect(requestBody(fetchMock, 1)).toEqual({
      description: '조회 화면',
      repoUrl: 'https://lab.ssafy.com/gscode/v2',
      status: 'ACTIVE',
    })
    expect(fetchMock).toHaveBeenCalledTimes(3)
    expect(wrapper.get('[role="status"]').text()).toBe('frontend 템플릿을 수정했습니다.')
    expect(document.body.querySelector('#template-form')).toBeNull()
  })

  it('지원 종료로 바꾸면 확인 창을 띄우고, 확인해야 보낸다', async () => {
    const deprecated = { ...FULLSTACK, status: 'DEPRECATED' as const }
    const fetchMock = fetchSequence(
      Response.json({ data: [FRONTEND, FULLSTACK] }),
      Response.json({ data: deprecated }),
      Response.json({ data: [FRONTEND, deprecated] }),
    )
    const wrapper = await mountView(fetchMock)
    await openEdit(wrapper, 'fullstack')

    await radioInBody('지원 종료').trigger('click')
    await buttonInBody('저장').trigger('click')
    await flushPromises()
    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(inBody('[role="alertdialog"]').text()).toContain(
      '새 프로젝트 등록 목록에서 빠집니다. 이미 만든 앱에는 영향 없습니다.',
    )

    // 취소하면 보내지 않고 수정 창으로 돌아갑니다.
    await buttonInBody('취소', '[role="alertdialog"]').trigger('click')
    await flushPromises()
    expect(document.body.querySelector('[role="alertdialog"]')).toBeNull()
    expect(fetchMock).toHaveBeenCalledTimes(1)

    await buttonInBody('저장').trigger('click')
    await flushPromises()
    await buttonInBody('지원 종료').trigger('click')
    await flushPromises()

    expect(requestBody(fetchMock, 1)).toEqual({
      description: null,
      repoUrl: FULLSTACK.repoUrl,
      status: 'DEPRECATED',
    })
    expect(wrapper.get('[role="status"]').text()).toBe('fullstack 템플릿을 수정했습니다.')
    expect(wrapper.findAll('tbody tr')[1]?.text()).toContain('지원 종료')
  })

  it('이미 지원 종료한 템플릿을 고칠 때와 다시 지원할 때는 확인 창 없이 보낸다', async () => {
    const fetchMock = fetchSequence(
      Response.json({ data: [LEGACY] }),
      Response.json({ data: { ...LEGACY, status: 'ACTIVE' } }),
      Response.json({ data: [{ ...LEGACY, status: 'ACTIVE' }] }),
    )
    const wrapper = await mountView(fetchMock)
    await openEdit(wrapper, 'legacy')

    await radioInBody('지원 중').trigger('click')
    await buttonInBody('저장').trigger('click')
    await flushPromises()

    expect(document.body.querySelector('[role="alertdialog"]')).toBeNull()
    expect(requestBody(fetchMock, 1)).toMatchObject({ status: 'ACTIVE' })
  })

  it('저장소 주소가 비면 보내지 않고, 서버가 저장소 주소를 거절하면 입력란 아래에 이유를 보여 준다', async () => {
    const reason =
      '플랫폼 GitLab 계정으로 읽을 수 없는 저장소입니다. 주소와 저장소 권한을 확인해 주세요.'
    const fetchMock = fetchSequence(
      Response.json({ data: [FRONTEND] }),
      errorResponse(400, 'ERR-COMMON-01', '잘못된 요청입니다.', [{ field: 'repoUrl', reason }]),
    )
    const wrapper = await mountView(fetchMock)
    await openEdit(wrapper, 'frontend')

    await inBody('[name="repoUrl"]').setValue('  ')
    await buttonInBody('저장').trigger('click')
    await flushPromises()
    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(inBody('[name="repoUrl"]').attributes('aria-invalid')).toBe('true')

    await inBody('[name="repoUrl"]').setValue('https://lab.ssafy.com/gscode/missing')
    await buttonInBody('저장').trigger('click')
    await flushPromises()
    expect(fetchMock).toHaveBeenCalledTimes(2)
    expect(inBody('#template-form [role="alert"]').text()).toBe(reason)
    expect(inBody('[name="repoUrl"]').attributes('aria-invalid')).toBe('true')
  })

  it('마지막 지원 중 템플릿이면(409) 확인 창을 닫고 수정 창에 서버 이유를 보여 준다', async () => {
    const message =
      '지원 중인 템플릿이 하나는 있어야 합니다. 다른 템플릿을 먼저 지원 중으로 바꿔 주세요.'
    const fetchMock = fetchSequence(
      Response.json({ data: [FRONTEND, LEGACY] }),
      errorResponse(409, 'ERR-TMPL-02', message),
    )
    const wrapper = await mountView(fetchMock)
    await openEdit(wrapper, 'frontend')

    await radioInBody('지원 종료').trigger('click')
    await buttonInBody('저장').trigger('click')
    await flushPromises()
    await buttonInBody('지원 종료').trigger('click')
    await flushPromises()

    expect(document.body.querySelector('[role="alertdialog"]')).toBeNull()
    expect(inBody('#template-form [role="alert"]').text()).toBe(message)
    expect(fetchMock).toHaveBeenCalledTimes(2)
  })
})
