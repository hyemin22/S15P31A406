vi.mock('@/api/favorite', () => ({
  listFavorites: vi.fn<typeof import('@/api/favorite').listFavorites>(),
  addFavorite: vi.fn<typeof import('@/api/favorite').addFavorite>(),
  removeFavorite: vi.fn<typeof import('@/api/favorite').removeFavorite>(),
}))

import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { addFavorite, listFavorites, removeFavorite } from '@/api/favorite'
import { ApiError } from '@/api/http'
import { useFavorites } from '@/lib/favorites'
import FavoriteToggle from '@/components/project/FavoriteToggle.vue'

beforeEach(() => {
  vi.clearAllMocks()
  // 모듈에 하나뿐인 즐겨찾기 상태를 테스트마다 비웁니다(다른 사람으로 바꾸면 비움).
  useFavorites().setFavoriteOwner('reset')
  useFavorites().setFavoriteOwner(null)
  vi.mocked(listFavorites).mockResolvedValue({ data: [], page: 1, totalCount: 0 })
})

function mountStar(favorite = false) {
  return mount(FavoriteToggle, { props: { projectId: 7, name: '유류 재고', favorite } })
}

describe('즐겨찾기 별표', () => {
  it('누르면 바로 바뀌고 저장한 뒤 사이드바 목록을 다시 받는다', async () => {
    let finish: () => void = () => {}
    vi.mocked(addFavorite).mockImplementationOnce(() => new Promise((done) => (finish = done)))
    const wrapper = mountStar()
    const button = wrapper.get('button')
    expect(button.attributes('aria-label')).toBe('유류 재고 즐겨찾기에 추가')
    expect(button.attributes('aria-pressed')).toBe('false')

    await button.trigger('click')
    expect(button.attributes('aria-pressed')).toBe('true')
    expect(button.attributes('aria-label')).toBe('유류 재고 즐겨찾기 해제')
    // 저장이 끝나기 전에는 다시 누를 수 없습니다.
    expect(button.attributes('disabled')).toBeDefined()
    finish()
    await flushPromises()
    expect(addFavorite).toHaveBeenCalledWith(7)
    expect(listFavorites).toHaveBeenCalledTimes(1)
    expect(button.attributes('disabled')).toBeUndefined()
  })

  it('저장에 실패하면 이전 상태로 되돌리고 이유를 알린다', async () => {
    vi.mocked(removeFavorite).mockRejectedValueOnce(
      new ApiError(503, 'ERR-COMMON-08', '잠시 후 다시 시도해 주세요.'),
    )
    const wrapper = mountStar(true)
    await wrapper.get('button').trigger('click')
    await flushPromises()
    expect(removeFavorite).toHaveBeenCalledWith(7)
    expect(wrapper.get('button').attributes('aria-pressed')).toBe('true')
    expect(wrapper.get('[role="alert"]').text()).toBe('잠시 후 다시 시도해 주세요.')
    expect(listFavorites).not.toHaveBeenCalled()
  })

  it('같은 앱의 별표는 화면 여러 곳에서 같은 상태를 보여 준다', async () => {
    vi.mocked(addFavorite).mockResolvedValue()
    const card = mountStar()
    const header = mountStar()
    await card.get('button').trigger('click')
    await flushPromises()
    expect(header.get('button').attributes('aria-pressed')).toBe('true')
  })
})
