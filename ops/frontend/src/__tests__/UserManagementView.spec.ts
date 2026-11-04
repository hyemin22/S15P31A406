import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import UserManagementView from '@/views/UserManagementView.vue'
import XDropdown from '@/components/x/XDropdown.vue'
import { ApiError } from '@/api/client'
import type * as userApi from '@/api/user'
import {
  changeUserProjectLimit,
  changeUserRole,
  getMyMemberId,
  getUsers,
  isUserApiAvailable,
  type ManagedUser,
} from '@/api/user'

vi.mock('@/api/user', async (importOriginal) => ({
  ...(await importOriginal<typeof userApi>()),
  isUserApiAvailable: vi.fn<typeof userApi.isUserApiAvailable>(),
  getMyMemberId: vi.fn<typeof userApi.getMyMemberId>(),
  getUsers: vi.fn<typeof userApi.getUsers>(),
  changeUserRole: vi.fn<typeof userApi.changeUserRole>(),
  changeUserProjectLimit: vi.fn<typeof userApi.changeUserProjectLimit>(),
}))

const SELF: ManagedUser = {
  userId: 1,
  name: '테스트 관리자',
  email: 'admin@example.invalid',
  employeeNo: null,
  department: null,
  role: 'ADMIN',
  status: 'ACTIVE',
  identityProvider: 'CORP',
  projectLimit: 5,
  createdAt: '2026-01-02T09:00:00+09:00',
  updatedAt: '2026-01-02T09:00:00+09:00',
}
const OTHER: ManagedUser = {
  ...SELF,
  userId: 2,
  name: '테스트 현업자',
  email: 'developer@example.invalid',

  role: 'DEVELOPER',
  identityProvider: 'DEV',
}

async function mountView(path = '/users') {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/users', name: 'user-management', component: UserManagementView }],
  })
  await router.push(path)
  await router.isReady()
  const wrapper = mount(UserManagementView, {
    attachTo: document.body,
    global: { plugins: [router] },
  })
  await flushPromises()
  return { wrapper, router }
}

/** 대화상자는 body로 옮겨 그려지므로 document에서 찾습니다. */
function dialog(): HTMLElement | null {
  return document.querySelector('[role="dialog"]')
}

function saveButton(): HTMLButtonElement {
  const found = [...dialog()!.querySelectorAll('button')].find(
    (button) => button.textContent?.trim() === '저장',
  )
  if (!found) throw new Error('저장 버튼이 없습니다.')
  return found
}

async function openChangeFor(wrapper: Awaited<ReturnType<typeof mountView>>['wrapper']) {
  await wrapper.get('[aria-label="테스트 현업자 수정"]').trigger('click')
  await flushPromises()
  // 새 역할은 x-radio-field의 라디오이므로 라벨 글자로 찾아 고릅니다.
  ;[...document.querySelectorAll<HTMLInputElement>('[role="dialog"] input[type="radio"]')]
    .find((radio) => radio.closest('label')?.textContent?.includes('승인자'))
    ?.click()
  await flushPromises()
}

enableAutoUnmount(afterEach)

describe('UserManagementView', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    vi.mocked(isUserApiAvailable).mockReturnValue(true)
    vi.mocked(getMyMemberId).mockResolvedValue(1)
    vi.mocked(getUsers).mockResolvedValue({ items: [SELF, OTHER], page: 1, totalCount: 12 })
  })

  it('사용자 목록을 보여 주고 본인 계정은 수정 창에서 역할 선택을 막는다', async () => {
    const { wrapper } = await mountView()

    expect(wrapper.find('h2').text()).toBe('사용자 · 역할')
    expect(wrapper.text()).toContain('테스트 현업자')
    expect(wrapper.text()).toContain('등록 사용자 12명')
    expect(wrapper.text()).toContain('2026.01.02')
    expect(wrapper.get('button[aria-label="1페이지"]').attributes('aria-current')).toBe('page')
    expect(wrapper.find('button[aria-label="2페이지"]').exists()).toBe(true)
    expect(getUsers).toHaveBeenCalledWith({ keyword: '', role: null, page: 1, size: 10 })

    await wrapper.get('[aria-label="테스트 관리자 수정"]').trigger('click')
    await flushPromises()
    const radios = [...dialog()!.querySelectorAll<HTMLInputElement>('input[type="radio"]')]
    expect(radios.length).toBe(3)
    expect(radios.every((radio) => radio.disabled)).toBe(true)
    expect(dialog()?.textContent).toContain('자신의 역할은 변경할 수 없습니다.')
  })

  it('이름 · 사번 · 부서를 각각의 열에 보여 주고, 없는 값은 —로 둔다', async () => {
    vi.mocked(getUsers).mockResolvedValue({
      items: [{ ...SELF, employeeNo: 'TEST-001', department: 'SSAFY 프로젝트' }, OTHER],
      page: 1,
      totalCount: 2,
    })
    const { wrapper } = await mountView()
    const headers = wrapper.findAll('thead th').map((th) => th.text())
    expect(headers.slice(0, 3)).toEqual(['사용자', '사번', '부서'])
    const [self, other] = wrapper
      .findAll('tbody tr')
      .map((tr) => tr.findAll('td').map((td) => td.text()))
    expect(self!.slice(1, 3)).toEqual(['TEST-001', 'SSAFY 프로젝트'])
    expect(self![0]).not.toContain('TEST-001')
    expect(other!.slice(1, 3)).toEqual(['—', '—'])
  })

  it('회원마다 로그인한 Entra 테넌트를 회사·개발용·알 수 없음으로 보여 준다', async () => {
    const legacy: ManagedUser = {
      ...OTHER,
      userId: 3,
      name: '옛 회원',
      identityProvider: null,
    }
    vi.mocked(getUsers).mockResolvedValue({ items: [SELF, OTHER, legacy], page: 1, totalCount: 3 })
    const { wrapper } = await mountView()

    expect(wrapper.findAll('th').map((th) => th.text())).toContain('로그인')
    const rows = wrapper.findAll('tbody tr')
    expect(rows[0]?.findAll('td')[3]?.text()).toBe('회사')
    expect(rows[1]?.findAll('td')[3]?.text()).toBe('개발용')
    expect(rows[2]?.findAll('td')[3]?.text()).toBe('알 수 없음')

    // 수정 대화상자에도 대상 회원의 로그인 테넌트를 보여 줍니다.
    await openChangeFor(wrapper)
    expect(dialog()?.textContent).toContain('개발용')
  })

  it('조건이 그대로여도 검색을 누르면 목록을 다시 부른다', async () => {
    const { wrapper } = await mountView()
    expect(getUsers).toHaveBeenCalledTimes(1)

    await wrapper.get('form').trigger('submit')
    await flushPromises()

    expect(getUsers).toHaveBeenCalledTimes(2)
  })

  it('검색어·역할 필터·페이지를 라우트 쿼리에 두고 API로 넘긴다', async () => {
    const { wrapper, router } = await mountView()

    await wrapper.get('input[aria-label="이름·사번·부서·이메일 검색"]').setValue(' 테스트 ')
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    expect(router.currentRoute.value.query).toEqual({ keyword: '테스트' })
    expect(getUsers).toHaveBeenLastCalledWith({ keyword: '테스트', role: null, page: 1, size: 10 })

    wrapper
      .findAllComponents(XDropdown)
      .find((item) => item.find('[aria-label="역할"]').exists())
      ?.vm.$emit('update:modelValue', 'ADMIN')
    await flushPromises()
    // 역할은 고르기만 해서는 걸지 않고 검색을 눌러야 겁니다.
    expect(router.currentRoute.value.query).toEqual({ keyword: '테스트' })
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    expect(getUsers).toHaveBeenLastCalledWith({
      keyword: '테스트',
      role: 'ADMIN',
      page: 1,
      size: 10,
    })

    wrapper.get<HTMLButtonElement>('button[aria-label="다음 페이지"]').element.click()
    await flushPromises()
    expect(router.currentRoute.value.query).toEqual({ keyword: '테스트', role: 'ADMIN', page: '2' })
    expect(getUsers).toHaveBeenLastCalledWith({
      keyword: '테스트',
      role: 'ADMIN',
      page: 2,
      size: 10,
    })
  })

  it('수정 대화상자에서 고른 역할로 바꾸고 결과를 알린 뒤 목록을 다시 불러온다', async () => {
    vi.mocked(changeUserRole).mockResolvedValue({ ...OTHER, role: 'REVIEWER' })
    const { wrapper } = await mountView()

    await wrapper.get('[aria-label="테스트 현업자 수정"]').trigger('click')
    await flushPromises()
    expect(dialog()?.textContent).toContain('테스트 현업자')
    // 아무것도 바꾸지 않으면 저장할 수 없고, 로그인 종료 안내도 보이지 않습니다.
    expect(saveButton().disabled).toBe(true)
    expect(dialog()?.textContent).not.toContain('기존 로그인이 종료됩니다')

    await openChangeFor(wrapper)
    expect(dialog()?.textContent).toContain('기존 로그인이 종료됩니다')
    const callsBefore = vi.mocked(getUsers).mock.calls.length
    saveButton().click()
    await flushPromises()

    expect(changeUserRole).toHaveBeenCalledWith(2, 'REVIEWER')
    expect(changeUserProjectLimit).not.toHaveBeenCalled()
    expect(dialog()).toBeNull()
    expect(wrapper.get('[role="status"]').text()).toContain(
      '테스트 현업자님의 역할을 ‘승인자’로 변경했습니다.',
    )
    expect(vi.mocked(getUsers).mock.calls.length).toBe(callsBefore + 1)
  })

  it('자기 역할 변경 거절은 대화상자 안에 안내한다', async () => {
    vi.mocked(changeUserRole).mockRejectedValue(
      new ApiError(403, 'ERR-USER-04', '자신의 역할은 변경할 수 없습니다.'),
    )
    const { wrapper } = await mountView()

    await openChangeFor(wrapper)
    saveButton().click()
    await flushPromises()

    expect(dialog()?.querySelector('[role="alert"]')?.textContent).toContain(
      '자신의 역할은 변경할 수 없습니다.',
    )
  })

  it('마지막 관리자 보호(409)는 대화상자를 닫고 위쪽에 알린 뒤 다시 불러온다', async () => {
    vi.mocked(changeUserRole).mockRejectedValue(
      new ApiError(409, 'ERR-USER-05', '마지막 관리자의 역할은 변경할 수 없습니다.'),
    )
    const { wrapper } = await mountView()

    await openChangeFor(wrapper)
    const callsBefore = vi.mocked(getUsers).mock.calls.length
    saveButton().click()
    await flushPromises()

    expect(dialog()).toBeNull()
    expect(wrapper.get('[role="alert"]').text()).toContain(
      '마지막 관리자의 역할은 변경할 수 없습니다.',
    )
    expect(vi.mocked(getUsers).mock.calls.length).toBe(callsBefore + 1)
  })

  it('프로젝트 상한을 보여 주고, 본인 계정도 상한을 바꿀 수 있다', async () => {
    vi.mocked(getUsers).mockResolvedValue({
      items: [SELF, { ...OTHER, projectLimit: 8 }],
      page: 1,
      totalCount: 2,
    })
    const { wrapper } = await mountView()

    const headers = wrapper.findAll('thead th').map((th) => th.text())
    const column = headers.indexOf('프로젝트 상한')
    const cells = wrapper.findAll('tbody tr').map((tr) => tr.findAll('td')[column]!.text())
    expect(cells).toEqual(['5개', '8개'])

    await wrapper.get('[aria-label="테스트 관리자 수정"]').trigger('click')
    await flushPromises()
    const input = dialog()!.querySelector<HTMLInputElement>('input[aria-label="프로젝트 상한"]')!
    expect(input.disabled).toBe(false)
  })

  it('입력한 프로젝트 상한으로 바꾸고 결과를 알린 뒤 목록을 다시 불러온다', async () => {
    vi.mocked(changeUserProjectLimit).mockResolvedValue({ ...OTHER, projectLimit: 10 })
    const { wrapper } = await mountView()

    await wrapper.get('[aria-label="테스트 현업자 수정"]').trigger('click')
    await flushPromises()
    expect(dialog()?.textContent).toContain('기본은 5개입니다.')
    const input = dialog()!.querySelector<HTMLInputElement>('input[aria-label="프로젝트 상한"]')!
    expect(input.value).toBe('5')
    // 같은 값이면 저장할 수 없습니다.
    expect(saveButton().disabled).toBe(true)

    input.value = '101'
    input.dispatchEvent(new Event('input'))
    await flushPromises()
    expect(dialog()?.querySelector('[role="alert"]')?.textContent).toContain('0~100 사이')
    expect(saveButton().disabled).toBe(true)

    input.value = '10'
    input.dispatchEvent(new Event('input'))
    await flushPromises()
    const callsBefore = vi.mocked(getUsers).mock.calls.length
    saveButton().click()
    await flushPromises()

    expect(changeUserProjectLimit).toHaveBeenCalledWith(2, 10)
    expect(changeUserRole).not.toHaveBeenCalled()
    expect(dialog()).toBeNull()
    expect(wrapper.get('[role="status"]').text()).toContain(
      '테스트 현업자님의 프로젝트 상한을 10개로 변경했습니다.',
    )
    expect(vi.mocked(getUsers).mock.calls.length).toBe(callsBefore + 1)
  })

  it('역할과 상한을 함께 바꾸면 상한부터 저장하고, 역할만 실패하면 다시 저장할 때 역할만 보낸다', async () => {
    vi.mocked(changeUserProjectLimit).mockResolvedValue({ ...OTHER, projectLimit: 10 })
    vi.mocked(changeUserRole)
      .mockRejectedValueOnce(new ApiError(0, null, '네트워크 오류'))
      .mockResolvedValueOnce({ ...OTHER, role: 'REVIEWER', projectLimit: 10 })
    const { wrapper } = await mountView()

    await openChangeFor(wrapper)
    const input = dialog()!.querySelector<HTMLInputElement>('input[aria-label="프로젝트 상한"]')!
    input.value = '10'
    input.dispatchEvent(new Event('input'))
    await flushPromises()
    saveButton().click()
    await flushPromises()

    expect(changeUserProjectLimit).toHaveBeenCalledWith(2, 10)
    expect(dialog()?.querySelector('[role="alert"]')?.textContent).toContain(
      '프로젝트 상한은 변경했습니다.',
    )

    saveButton().click()
    await flushPromises()
    expect(changeUserProjectLimit).toHaveBeenCalledTimes(1)
    expect(changeUserRole).toHaveBeenCalledTimes(2)
    expect(dialog()).toBeNull()
    expect(wrapper.get('[role="status"]').text()).toContain(
      '테스트 현업자님의 역할을 ‘승인자’로 변경했습니다.',
    )
  })

  it('목록을 불러오지 못하면 오류를 안내한다', async () => {
    vi.mocked(getUsers).mockRejectedValue(new ApiError(403, 'ERR-AUTH-04', '권한 없음'))
    const { wrapper } = await mountView()

    expect(wrapper.get('[role="alert"]').text()).toBe('권한이 없습니다.')
    expect(wrapper.text()).not.toContain('아직 등록된 사용자가 없습니다')
  })

  it('검색 결과가 없으면 빈 목록 안내를 보여 주고, 초기화 버튼으로 조건을 푼다', async () => {
    vi.mocked(getUsers).mockResolvedValue({ items: [], page: 1, totalCount: 0 })
    const { wrapper, router } = await mountView('/users?keyword=없는사람')

    expect(wrapper.text()).toContain('검색 결과가 없습니다.')
    await wrapper.get('form[role="search"] button[aria-label="초기화"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query).toEqual({})
    expect(
      wrapper.get<HTMLInputElement>('input[aria-label="이름·사번·부서·이메일 검색"]').element.value,
    ).toBe('')
  })

  it('인증 서버 주소가 없으면 사용자 API를 부르지 않고 안내한다', async () => {
    vi.mocked(isUserApiAvailable).mockReturnValue(false)
    const { wrapper } = await mountView()

    expect(wrapper.get('[role="alert"]').text()).toContain('인증 서버 주소')
    expect(getUsers).not.toHaveBeenCalled()
    expect(getMyMemberId).not.toHaveBeenCalled()
  })
})
