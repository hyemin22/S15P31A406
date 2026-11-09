vi.mock('@/auth/runtime', async () => {
  const { ref } = await import('vue')
  const session = { ensure: async () => {}, info: ref({ memberId: '11', roles: ['DEVELOPER'] }) }
  return { getSession: () => session }
})

import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { getSession } from '@/auth/runtime'
import router from '../router'
import GuideHomeView from '../views/GuideHomeView.vue'

async function mountView(roles = ['DEVELOPER']) {
  getSession().info.value = { memberId: '11', roles } as never
  await router.push('/guide')
  const wrapper = mount(GuideHomeView, { global: { plugins: [router] }, attachTo: document.body })
  await flushPromises()
  return wrapper
}

function chapterTitles(wrapper: Awaited<ReturnType<typeof mountView>>) {
  return wrapper.findAll('.guide-home__chapter-title').map((title) => title.text())
}

afterEach(() => {
  document.body.innerHTML = ''
})

describe('GuideHomeView', () => {
  it('현업자의 다섯 단계와 단계별 가이드 링크를 보여 준다', async () => {
    const wrapper = await mountView()
    const stages = wrapper.findAll('.guide-home__stage')

    expect(stages.map((stage) => stage.get('.guide-home__stage-title').text())).toEqual([
      '준비하기',
      '기획하기',
      '개발하기',
      '확인용 배포',
      '공개 요청',
    ])
    const deploy = stages[3]!.findAll('a')
    expect(deploy.map((link) => link.text())).toEqual([
      '확인용 배포하고 화면 검토하기',
      '배포가 실패했을 때',
    ])
    expect(deploy[0]!.attributes('href')).toBe('/guide/dev-deploy')
  })

  it('로그인한 사람의 역할을 먼저 고르고, 다른 역할을 누르면 그 역할의 가이드를 보여 준다', async () => {
    const wrapper = await mountView()
    expect(wrapper.get('[role="radio"][aria-checked="true"]').text()).toBe('현업자')
    expect(chapterTitles(wrapper)).toContain('AI 개발 환경 준비')

    const approver = wrapper.findAll('[role="radio"]').find((b) => b.text() === '승인자')!
    await approver.trigger('click')
    expect(chapterTitles(wrapper)).toEqual(['배포 승인'])
  })

  it('관리자는 관리자 가이드를 먼저 본다', async () => {
    const wrapper = await mountView(['ADMIN'])
    expect(wrapper.get('[role="radio"][aria-checked="true"]').text()).toBe('관리자')
    expect(chapterTitles(wrapper)).toEqual(['배포 승인', '운영 관리'])
  })

  it('검색하면 맞는 가이드만 보여 주고, 없으면 안내한다', async () => {
    const wrapper = await mountView()
    const input = wrapper.get('input[aria-label="가이드 검색"]')

    await input.setValue('공개 요청')
    const results = wrapper.findAll('.guide-home__result-title').map((link) => link.text())
    expect(results).toEqual(expect.arrayContaining(['공개 요청 제출', '요청 현황과 보완 요청']))
    expect(wrapper.find('.guide-home__track').exists()).toBe(false)

    await input.setValue('없는낱말xyz')
    expect(wrapper.get('.guide-home__empty').text()).toContain(
      '「없는낱말xyz」에 맞는 가이드가 없습니다',
    )

    await input.setValue('')
    expect(wrapper.find('.guide-home__track').exists()).toBe(true)
  })

  it('막혔을 때의 문의 쓰기 버튼은 문의 쓰기 화면으로 간다', async () => {
    const wrapper = await mountView()
    const ask = wrapper.findAll('a').find((link) => link.text() === '문의 쓰기')!
    expect(ask.attributes('href')).toBe('/inquiries/new')
  })
})
