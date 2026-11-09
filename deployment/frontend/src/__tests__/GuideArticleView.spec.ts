vi.mock('@/auth/runtime', async () => {
  const { ref } = await import('vue')
  const session = { ensure: async () => {}, info: ref({ memberId: '11', roles: ['DEVELOPER'] }) }
  return { getSession: () => session }
})

import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import router from '../router'
import GuideArticleView from '../views/GuideArticleView.vue'

async function mountGuide(slug: string) {
  await router.push(`/guide/${slug}`)
  const wrapper = mount(GuideArticleView, {
    props: { slug },
    global: { plugins: [router] },
    attachTo: document.body,
  })
  await flushPromises()
  return wrapper
}

afterEach(() => {
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('GuideArticleView', () => {
  it('구역마다 번호 · 제목 · 캡처 표시 · 단계를 보여 주고, 단계 목록을 오른쪽에 둔다', async () => {
    const wrapper = await mountGuide('dev-deploy')

    expect(wrapper.get('h1').text()).toBe('확인용 배포하고 화면 검토하기')
    expect(document.title).toBe('확인용 배포하고 화면 검토하기 | GSCode 배포 포털')
    const sections = wrapper.findAll('.guide-article__section-title')
    expect(sections).toHaveLength(5)
    expect(sections[0]!.text()).toBe('1 AI에게 확인용 배포를 요청합니다')

    const first = wrapper.get('#step-1')
    expect(first.findAll('.guide-shot__mark').map((mark) => mark.attributes('data-n'))).toEqual([
      '1',
      '2',
      '3',
    ])
    expect(first.findAll('.guide-steps__no').map((no) => no.text())).toEqual(['1', '2', '3'])
    expect(first.get('img').attributes('alt')).toBe('Codex: 구현 결과와 확인용 배포 질문')

    const toc = wrapper.get('aside[aria-label="이 가이드의 단계"]').findAll('a')
    expect(toc.map((link) => link.attributes('href'))).toEqual([
      '#step-1',
      '#step-2',
      '#step-3',
      '#step-4',
      '#step-5',
      '#trouble',
    ])
  })

  it('화면에 표시가 없는 단계는 숫자 대신 점을 붙인다', async () => {
    const wrapper = await mountGuide('deploy-failed')
    const items = wrapper.findAll('.guide-steps__item')

    expect(items.map((item) => item.find('.guide-steps__no').exists())).toEqual([
      true,
      false,
      true,
      true,
    ])
    expect(items[1]!.get('.guide-steps__dot').text()).toBe('•')
    expect(wrapper.findAll('.guide-steps__no').map((no) => no.text())).toEqual(['1', '2', '3'])
  })

  it('AI 문구를 복사하고, 복사하지 못하면 직접 복사하도록 안내한다', async () => {
    const writeText = vi.fn<(text: string) => Promise<void>>(async () => {})
    vi.stubGlobal('navigator', { clipboard: { writeText } })
    const wrapper = await mountGuide('dev-deploy')
    const copy = wrapper.get('#step-1 .guide-article__prompt button')

    await copy.trigger('click')
    await flushPromises()
    expect(writeText).toHaveBeenCalledWith('확인용 주소에 배포해 줘')
    expect(copy.text()).toBe('복사했어요')

    writeText.mockRejectedValueOnce(new Error('denied'))
    await copy.trigger('click')
    await flushPromises()
    expect(wrapper.get('[role="alert"]').text()).toContain('Ctrl+C')
  })

  it('구역이 하나인 가이드는 번호와 오른쪽 단계 목록을 두지 않는다', async () => {
    const wrapper = await mountGuide('find-apps')

    expect(wrapper.find('.guide-article__section-no').exists()).toBe(false)
    expect(wrapper.find('aside').exists()).toBe(false)
    expect(wrapper.get('.guide-article__notice--tip').text()).toContain('공개되어 운영 중인 앱만')
  })

  it('앞뒤 가이드로 가는 링크를 둔다', async () => {
    const wrapper = await mountGuide('dev-deploy')
    const pager = wrapper.get('nav[aria-label="이전 · 다음 가이드"]').findAll('a')

    expect(pager.map((link) => link.attributes('href'))).toEqual([
      '/guide/design-and-build',
      '/guide/deploy-failed',
    ])
  })

  it('없는 가이드는 찾을 수 없다고 알리고 가이드 홈으로 안내한다', async () => {
    const wrapper = await mountGuide('no-such-guide')

    expect(wrapper.text()).toContain('찾는 가이드가 없습니다')
    expect(
      wrapper
        .findAll('a')
        .find((link) => link.text() === '가이드 홈으로')
        ?.attributes('href'),
    ).toBe('/guide')
  })
})
