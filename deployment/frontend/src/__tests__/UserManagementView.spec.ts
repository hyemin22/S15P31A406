import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { ref } from 'vue'
import UserManagementView from '@/views/UserManagementView.vue'
import { changeUserRole, getUsers, type ManagedUser } from '@/api/users'

vi.mock('@/api/users', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/users')>()),
  getUsers: vi.fn<typeof getUsers>(),
  changeUserRole: vi.fn<typeof changeUserRole>(),
}))
vi.mock('@/auth/runtime', () => ({
  getSession: () => ({ info: ref({ memberId: '1', roles: ['ADMIN'] }) }),
}))
const self: ManagedUser = {
  userId: 1,
  name: '테스트 관리자',
  email: 'admin@example.invalid',
  employeeNo: 'TEST-001',
  role: 'ADMIN',
  status: 'ACTIVE',
  createdAt: '2026-01-01T00:00:00Z',
  updatedAt: '2026-01-01T00:00:00Z',
}
const other: ManagedUser = {
  ...self,
  userId: 2,
  name: '테스트 현업자',
  email: 'developer@example.invalid',
  employeeNo: 'TEST-002',
  role: 'DEVELOPER',
}
let wrapper: VueWrapper
beforeEach(() => {
  vi.mocked(getUsers)
    .mockReset()
    .mockResolvedValue({ data: [self, other], page: 1, totalCount: 12 })
  vi.mocked(changeUserRole).mockReset()
})
afterEach(() => {
  wrapper?.unmount()
  document.body.innerHTML = ''
})
async function render() {
  wrapper = mount(UserManagementView, {
    attachTo: document.body,
    global: { stubs: { RouterLink: { template: '<a><slot /></a>' } } },
  })
  await flushPromises()
}
describe('사용자 관리', () => {
  it('실제 조회 결과와 본인 계정 보호를 표시한다', async () => {
    await render()
    expect(wrapper.text()).toContain('테스트 현업자')
    expect(
      wrapper.get('[aria-label="테스트 관리자 역할 변경"]').attributes('disabled'),
    ).toBeDefined()
    expect(
      wrapper.get('[aria-label="테스트 현업자 역할 변경"]').attributes('disabled'),
    ).toBeUndefined()
    expect(wrapper.text()).toContain('1 / 2')
  })
  it('검색은 첫 페이지에서 적용하고 페이지와 역할 필터를 API로 전달한다', async () => {
    await render()
    await wrapper.get('[aria-label="다음 페이지"]').trigger('click')
    await flushPromises()
    expect(getUsers).toHaveBeenLastCalledWith('', '', 2, 10, expect.any(AbortSignal))
    await wrapper.get('input').setValue('테스트')
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    expect(getUsers).toHaveBeenLastCalledWith('테스트', '', 1, 10, expect.any(AbortSignal))
    await wrapper.get('[aria-label="역할 필터"]').findAll('button')[3]?.trigger('click')
    await flushPromises()
    expect(getUsers).toHaveBeenLastCalledWith('테스트', 'ADMIN', 1, 10, expect.any(AbortSignal))
  })
  it('오류 후 재시도와 검색 결과 없음 상태를 표시한다', async () => {
    vi.mocked(getUsers).mockRejectedValueOnce(new Error('offline'))
    await render()
    expect(wrapper.get('[role="alert"]').text()).toContain('불러오지 못했습니다')
    vi.mocked(getUsers).mockResolvedValueOnce({ data: [], page: 1, totalCount: 0 })
    const button = wrapper.findAll('button').find((button) => button.text() === '다시 불러오기')
    await button?.trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('아직 등록된 사용자가 없습니다')
  })
  it('역할 선택만으로 저장하지 않고 확인 후 정확한 사용자와 역할을 전송한다', async () => {
    await render()
    await wrapper.get('[aria-label="테스트 현업자 역할 변경"]').trigger('click')
    await flushPromises()
    expect(document.body.textContent).toContain('기존 로그인이 종료됩니다')
    document.getElementById('role-REVIEWER')?.click()
    await flushPromises()
    expect(changeUserRole).not.toHaveBeenCalled()
    vi.mocked(changeUserRole).mockResolvedValueOnce({ ...other, role: 'REVIEWER' })
    const apply = [...document.querySelectorAll('button')].find(
      (button) => button.textContent?.trim() === '역할 변경 적용',
    )
    expect(apply).toBeDefined()
    apply?.click()
    await flushPromises()
    expect(changeUserRole).toHaveBeenCalledWith(2, 'REVIEWER')
    expect(wrapper.text()).toContain('역할을 ‘승인자’로 변경했습니다')
  })
  it('역할 변경 실패는 대화상자에 표시하고 성공으로 처리하거나 재전송하지 않는다', async () => {
    await render()
    await wrapper.get('[aria-label="테스트 현업자 역할 변경"]').trigger('click')
    await flushPromises()
    document.getElementById('role-REVIEWER')?.click()
    await flushPromises()
    vi.mocked(changeUserRole).mockRejectedValueOnce(new Error('offline'))
    const apply = [...document.querySelectorAll('button')].find(
      (button) => button.textContent?.trim() === '역할 변경 적용',
    )
    apply?.click()
    await flushPromises()
    expect(changeUserRole).toHaveBeenCalledTimes(1)
    expect(document.querySelector('[role="alertdialog"]')).not.toBeNull()
    expect(document.querySelector('[role="alertdialog"] [role="alert"]')).not.toBeNull()
    expect(wrapper.text()).not.toContain('변경했습니다')
  })
})
