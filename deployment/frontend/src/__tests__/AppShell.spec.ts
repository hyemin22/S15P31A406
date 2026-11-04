// 앱 주소의 플랫폼 머리말(ADR 0024): iframe 경로, 제목 메시지(같은 출처의 iframe만), 사용자 영역, 로그아웃, 탭 아이콘, Preview 배지·탭 제목
import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'

import { faviconTags } from '../../vite.app-shell.config'
import AppShell from '../app-shell/AppShell.vue'
import {
  MAX_TITLE_LENGTH,
  cleanTitle,
  followFrame,
  frameSource,
  isPreviewHost,
  loadSession,
  parseSession,
  requestedTitle,
  tabTitle,
} from '../app-shell/shell'

const ORIGIN = window.location.origin
const SESSION = {
  appName: '유가 대시보드',
  memberName: '김현업',
  role: 'DEVELOPER',
  homeUrl: 'https://gscode.co.kr/',
}

function json(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

afterEach(() => {
  vi.unstubAllGlobals()
  window.history.replaceState(null, '', '/')
  document.title = ''
})

describe('frameSource', () => {
  it('주소창의 경로·쿼리·해시를 같은 출처의 절대 주소로 넘긴다', () => {
    expect(
      frameSource({
        origin: 'https://sales.gscode.co.kr',
        pathname: '/reports/2026',
        search: '?tab=1',
        hash: '#top',
      }),
    ).toBe('https://sales.gscode.co.kr/reports/2026?tab=1#top')
  })

  it('//로 시작하는 경로도 다른 사이트로 나가지 않는다', () => {
    const source = frameSource({
      origin: 'https://sales.gscode.co.kr',
      pathname: '//evil.example/x',
      search: '',
      hash: '',
    })
    expect(new URL(source).origin).toBe('https://sales.gscode.co.kr')
  })

  it('플랫폼 예약 경로는 앱 첫 화면으로 바꾼다', () => {
    expect(
      frameSource({
        origin: 'https://sales.gscode.co.kr',
        pathname: '/_gscode/shell/',
        search: '',
        hash: '',
      }),
    ).toBe('https://sales.gscode.co.kr/')
  })
})

describe('제목 메시지', () => {
  const frame = {} as Window
  const message = (data: unknown, origin = ORIGIN, source: unknown = frame) =>
    ({ data, origin, source }) as unknown as MessageEvent

  it('iframe 안 같은 출처 문서의 gscode:set-title만 받는다', () => {
    expect(
      requestedTitle(message({ type: 'gscode:set-title', title: '월간 보고' }), frame, ORIGIN),
    ).toBe('월간 보고')
    expect(requestedTitle(message({ type: 'gscode:set-title', title: '' }), frame, ORIGIN)).toBe('')
    expect(
      requestedTitle(
        message({ type: 'gscode:set-title', title: 'x' }, 'https://evil.example'),
        frame,
        ORIGIN,
      ),
    ).toBeNull()
    expect(
      requestedTitle(message({ type: 'gscode:set-title', title: 'x' }, ORIGIN, {}), frame, ORIGIN),
    ).toBeNull()
    expect(requestedTitle(message({ type: 'other', title: 'x' }), frame, ORIGIN)).toBeNull()
    expect(
      requestedTitle(message({ type: 'gscode:set-title', title: 1 }), frame, ORIGIN),
    ).toBeNull()
    expect(requestedTitle(message('gscode:set-title'), frame, ORIGIN)).toBeNull()
    expect(
      requestedTitle(message({ type: 'gscode:set-title', title: 'x' }), null, ORIGIN),
    ).toBeNull()
  })

  it('제어 문자·방향 문자를 지우고 길이를 자른다', () => {
    expect(cleanTitle('  월간\n\t보고‮서  ')).toBe('월간 보고 서')
    expect(cleanTitle('<b>굵게</b>')).toBe('<b>굵게</b>')
    expect(Array.from(cleanTitle('가'.repeat(200)))).toHaveLength(MAX_TITLE_LENGTH)
    expect(Array.from(cleanTitle('😀'.repeat(200)))).toHaveLength(MAX_TITLE_LENGTH)
  })
})

describe('탭 제목', () => {
  it('제목 오른쪽에 | GS칼텍스를 한 번만 붙이고, 제목이 없으면 GSCode를 쓴다', () => {
    expect(tabTitle('유가 대시보드')).toBe('유가 대시보드 | GS칼텍스')
    expect(tabTitle('')).toBe('GSCode | GS칼텍스')
    expect(tabTitle(null)).toBe('GSCode | GS칼텍스')
    expect(tabTitle('월간 보고 | GS칼텍스')).toBe('월간 보고 | GS칼텍스')
    expect(tabTitle('월간 보고 |GS칼텍스')).toBe('월간 보고 |GS칼텍스')
    expect(tabTitle('GS칼텍스')).toBe('GS칼텍스 | GS칼텍스')
    expect(tabTitle('유가 대시보드', false)).toBe('유가 대시보드 | GS칼텍스')
  })

  it('확인용 주소면 제목과 | GS칼텍스 사이에 (Preview)를 한 번만 붙인다', () => {
    expect(tabTitle('유가 대시보드', true)).toBe('유가 대시보드 (Preview) | GS칼텍스')
    expect(tabTitle('', true)).toBe('GSCode (Preview) | GS칼텍스')
    expect(tabTitle(null, true)).toBe('GSCode (Preview) | GS칼텍스')
    expect(tabTitle('월간 보고 | GS칼텍스', true)).toBe('월간 보고 (Preview) | GS칼텍스')
    expect(tabTitle('월간 보고 (Preview)', true)).toBe('월간 보고 (Preview) | GS칼텍스')
    expect(tabTitle('월간 보고 (preview) |GS칼텍스', true)).toBe('월간 보고 (preview) | GS칼텍스')
    expect(tabTitle('| GS칼텍스', true)).toBe('GSCode (Preview) | GS칼텍스')
  })
})

describe('탭 아이콘', () => {
  const html = readFileSync(join(import.meta.dirname, '../app-shell/index.html'), 'utf8')

  it('머리말 문서는 아이콘 파일을 따로 요청하지 않는다', () => {
    expect(html).not.toMatch(/<link[^>]+rel="(icon|apple-touch-icon)"/)
    expect(html).toContain('<title>GSCode | GS칼텍스</title>')
  })

  it('개발 서버·빌드가 공통 파비콘을 data: 주소로 넣는다', () => {
    const svg = readFileSync(join(import.meta.dirname, '../../public/favicon.svg'))
    expect(faviconTags()).toEqual([
      {
        tag: 'link',
        attrs: {
          rel: 'icon',
          type: 'image/svg+xml',
          href: 'data:image/svg+xml;base64,' + svg.toString('base64'),
        },
        injectTo: 'head',
      },
    ])
  })
})

describe('세션', () => {
  it('형식이 맞는 응답만 쓰고 https가 아닌 홈 주소는 버린다', () => {
    expect(parseSession(SESSION)).toEqual({
      appName: '유가 대시보드',
      memberName: '김현업',
      roleLabel: '현업자',
      homeUrl: 'https://gscode.co.kr/',
      preview: null,
    })
    expect(parseSession({ ...SESSION, environment: 'DEV' })?.preview).toBe(true)
    expect(parseSession({ ...SESSION, environment: 'PROD' })?.preview).toBe(false)
    expect(parseSession({ ...SESSION, environment: 'dev' })?.preview).toBeNull()
    expect(parseSession({ ...SESSION, homeUrl: 'javascript:alert(1)' })?.homeUrl).toBeNull()
    expect(parseSession({ ...SESSION, memberName: 3 })).toBeNull()
    expect(parseSession(null)).toBeNull()
  })

  it('인증 경로가 없거나(로컬) 실패하면 null이다', async () => {
    const html = vi.fn<typeof fetch>(
      async () => new Response('<html></html>', { headers: { 'Content-Type': 'text/html' } }),
    )
    expect(await loadSession(html)).toBeNull()
    expect(await loadSession(async () => json({}, 401))).toBeNull()
    expect(
      await loadSession(async () => {
        throw new TypeError('network')
      }),
    ).toBeNull()
    const ok = vi.fn<typeof fetch>(async () => json(SESSION))
    expect((await loadSession(ok))?.memberName).toBe('김현업')
    expect(ok).toHaveBeenCalledWith(
      '/_gscode/auth/session',
      expect.objectContaining({ credentials: 'same-origin' }),
    )
  })
})

describe('isPreviewHost', () => {
  it('<도메인>.dev.<기본 도메인>만 확인용 주소로 본다', () => {
    expect(isPreviewHost('sales.dev.gscode.co.kr')).toBe(true)
    expect(isPreviewHost('fuel-price-dashboard.dev.gscode.localhost')).toBe(true)
    expect(isPreviewHost('Sales.DEV.gscode.co.kr')).toBe(true)
    expect(isPreviewHost('sales.gscode.co.kr')).toBe(false)
    expect(isPreviewHost('sales-dev.gscode.co.kr')).toBe(false)
    expect(isPreviewHost('dev.gscode.co.kr')).toBe(false)
    expect(isPreviewHost('localhost')).toBe(false)
  })
})

describe('followFrame', () => {
  it('iframe 안 앱의 이동(새 문서·pushState·해시)을 주소창에 기록 없이 맞춘다', () => {
    const view = new EventTarget() as EventTarget & { location: URL; history: Partial<History> }
    view.location = new URL(ORIGIN + '/')
    view.history = {
      pushState: (_state: unknown, _unused: string, url?: string | URL | null) => {
        view.location = new URL(String(url), view.location)
      },
      replaceState: (_state: unknown, _unused: string, url?: string | URL | null) => {
        view.location = new URL(String(url), view.location)
      },
    }
    const frame = new EventTarget() as EventTarget & { contentWindow: unknown }
    frame.contentWindow = view
    const replace = vi.spyOn(window.history, 'replaceState')
    const push = vi.spyOn(window.history, 'pushState')
    const stop = followFrame(frame as unknown as HTMLIFrameElement)

    view.location = new URL(ORIGIN + '/reports?tab=2')
    frame.dispatchEvent(new Event('load'))
    expect(window.location.pathname + window.location.search).toBe('/reports?tab=2')
    view.history.pushState!(null, '', '/reports/7')
    expect(window.location.pathname).toBe('/reports/7')
    view.location = new URL(ORIGIN + '/reports/7#chart')
    view.dispatchEvent(new Event('hashchange'))
    expect(window.location.hash).toBe('#chart')
    // 다른 출처(로그인 이동 등)나 플랫폼 경로는 따라가지 않습니다.
    view.location = new URL('https://login.example/')
    view.dispatchEvent(new Event('popstate'))
    view.location = new URL(ORIGIN + '/_gscode/auth/start')
    view.dispatchEvent(new Event('popstate'))
    expect(window.location.pathname + window.location.hash).toBe('/reports/7#chart')
    expect(push).not.toHaveBeenCalled()
    expect(replace).toHaveBeenCalled()
    stop()
    replace.mockRestore()
    push.mockRestore()
  })
})

describe('AppShell', () => {
  it('같은 경로의 앱을 iframe으로 띄우고 앱 이름·사용자를 머리말에 보여 준다', async () => {
    window.history.replaceState(null, '', '/reports/2026?tab=1#top')
    vi.stubGlobal(
      'fetch',
      vi.fn<typeof fetch>(async () => json(SESSION)),
    )
    const wrapper = mount(AppShell, { attachTo: document.body })
    await flushPromises()
    const iframe = wrapper.get('iframe')
    expect(iframe.attributes('src')).toBe(ORIGIN + '/reports/2026?tab=1#top')
    expect(iframe.attributes('sandbox')).toBeUndefined()
    expect(wrapper.get('[data-testid="app-name"]').text()).toBe('유가 대시보드')
    expect(wrapper.text()).toContain('GSCode')
    const logo = wrapper.get('header img[alt=""]')
    expect(logo.attributes('src')).toContain('gs-symbol')
    // 포털 GNB와 같이 심벌을 흰 바탕 상자 없이 둡니다(S15P31A406-388).
    expect(logo.classes()).toContain('shell__logo')
    expect(wrapper.find('span.shell__logo').exists()).toBe(false)
    // 이름 · 역할은 글자로 두지 않고 내 정보 아이콘의 이름(aria-label)으로 알립니다(S15P31A406-497).
    expect(wrapper.text()).not.toContain('김현업')
    expect(wrapper.get('#shell-account').attributes('aria-label')).toBe('내 정보(김현업 · 현업자)')
    expect(wrapper.get('a').attributes('href')).toBe('https://gscode.co.kr/')
    expect(document.title).toBe('유가 대시보드 | GS칼텍스')

    const frameWindow = (iframe.element as HTMLIFrameElement).contentWindow
    const post = (data: unknown, origin = ORIGIN, source: unknown = frameWindow) =>
      window.dispatchEvent(new MessageEvent('message', { data, origin, source: source as Window }))
    post({ type: 'gscode:set-title', title: '월간 보고' })
    await flushPromises()
    expect(document.title).toBe('월간 보고 | GS칼텍스')
    post({ type: 'gscode:set-title', title: '다른 출처' }, 'https://evil.example')
    post({ type: 'gscode:set-title', title: '다른 창' }, ORIGIN, window)
    await flushPromises()
    expect(document.title).toBe('월간 보고 | GS칼텍스')
    post({ type: 'gscode:set-title', title: '월간 보고 | GS칼텍스' })
    await flushPromises()
    expect(document.title).toBe('월간 보고 | GS칼텍스')
    post({ type: 'gscode:set-title', title: '' })
    await flushPromises()
    expect(document.title).toBe('유가 대시보드 | GS칼텍스')
    wrapper.unmount()
  })

  it('확인용 주소면 앱 이름 오른쪽에 Preview 배지를 붙이고 탭 제목에 (Preview)를 넣는다', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn<typeof fetch>(async () => json({ ...SESSION, environment: 'DEV' })),
    )
    const wrapper = mount(AppShell, { attachTo: document.body })
    await flushPromises()
    const badge = wrapper.get('[data-testid="preview-badge"]')
    expect(badge.text()).toBe('Preview')
    // 앱 이름이 길어도 배지는 줄어들지 않습니다(flex-shrink: 0).
    expect(badge.classes()).toEqual(expect.arrayContaining(['x-badge', 'shell__preview']))
    expect(wrapper.get('[data-testid="app-name"]').element.nextElementSibling).toBe(badge.element)
    expect(document.title).toBe('유가 대시보드 (Preview) | GS칼텍스')

    const frameWindow = (wrapper.get('iframe').element as HTMLIFrameElement).contentWindow
    const post = (title: string) =>
      window.dispatchEvent(
        new MessageEvent('message', {
          data: { type: 'gscode:set-title', title },
          origin: ORIGIN,
          source: frameWindow,
        }),
      )
    post('월간 보고')
    await flushPromises()
    expect(document.title).toBe('월간 보고 (Preview) | GS칼텍스')
    post('월간 보고 (Preview) | GS칼텍스')
    await flushPromises()
    expect(document.title).toBe('월간 보고 (Preview) | GS칼텍스')
    post('')
    await flushPromises()
    expect(document.title).toBe('유가 대시보드 (Preview) | GS칼텍스')
    wrapper.unmount()
  })

  it('공개 주소면 Preview 배지가 없다', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn<typeof fetch>(async () => json({ ...SESSION, environment: 'PROD' })),
    )
    vi.stubGlobal('location', { ...window.location, hostname: 'sales.dev.gscode.co.kr' })
    const wrapper = mount(AppShell)
    await flushPromises()
    // 인증 서버가 알려 준 주소 종류가 호스트 이름보다 먼저입니다.
    expect(wrapper.find('[data-testid="app-name"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="preview-badge"]').exists()).toBe(false)
    expect(document.title).toBe('유가 대시보드 | GS칼텍스')
    wrapper.unmount()
  })

  it('주소 종류를 받지 못하면 호스트 이름으로 확인용 주소를 판단한다', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn<typeof fetch>(async () => new Response('', { status: 404 })),
    )
    vi.stubGlobal('location', {
      ...window.location,
      hostname: 'fuel-price-dashboard.dev.gscode.localhost',
    })
    const devHost = mount(AppShell)
    await flushPromises()
    expect(devHost.get('[data-testid="preview-badge"]').text()).toBe('Preview')
    expect(document.title).toBe('GSCode (Preview) | GS칼텍스')
    devHost.unmount()

    vi.stubGlobal('location', {
      ...window.location,
      hostname: 'fuel-price-dashboard.gscode.localhost',
    })
    vi.stubGlobal(
      'fetch',
      vi.fn<typeof fetch>(async () => json(SESSION)),
    )
    const publicHost = mount(AppShell)
    await flushPromises()
    expect(publicHost.find('[data-testid="preview-badge"]').exists()).toBe(false)
    expect(document.title).toBe('유가 대시보드 | GS칼텍스')
    publicHost.unmount()
  })

  // S15P31A406-497: 포털 GNB와 같이 오른쪽은 글자 없는 32px 아이콘 버튼이고, 이름은 aria-label과 아래쪽 팝오버로 알린다
  it('오른쪽 내 정보 · 로그아웃은 글자 없는 아이콘 버튼이고 호버 · 포커스하면 이름을 아래쪽 팝오버로 띄운다', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn<typeof fetch>(async () => json(SESSION)),
    )
    const wrapper = mount(AppShell, { attachTo: document.body })
    await flushPromises()
    const items = wrapper.get('header .shell__end').findAll(':scope > .shell__item')

    expect(items.map((item) => item.attributes('aria-label'))).toEqual([
      '내 정보(김현업 · 현업자)',
      '로그아웃',
    ])
    // 내 정보는 누를 곳이 없어 링크 · 버튼이 아닌 정보 표시용이고, 키보드로도 이름을 볼 수 있게 포커스를 받습니다.
    expect(items[0]!.element.tagName).toBe('SPAN')
    expect(items[0]!.attributes('role')).toBe('img')
    expect(items[0]!.attributes('tabindex')).toBe('0')
    expect(items[1]!.element.tagName).toBe('BUTTON')
    // 내 정보 아이콘은 포털 GNB와 같은 user-02이고, 예전의 둥근 배경(.shell__avatar)은 없습니다.
    expect(items.map((item) => item.get(':scope > .x-icon').attributes('data-icon'))).toEqual([
      'user-02',
      'log-out-01',
    ])
    expect(wrapper.find('.shell__avatar').exists()).toBe(false)
    for (const item of items) {
      expect(item.text()).toBe('')
      expect(item.attributes('title')).toBeUndefined()
      expect(item.get(':scope > .x-icon').attributes('style')).toContain('--x-size-icon-sm-md')

      const popover = document.getElementById(item.attributes('aria-describedby')!)!
      expect(popover.getAttribute('role')).toBe('tooltip')
      expect(popover.textContent?.trim()).toBe(item.attributes('aria-label'))
      // 오른쪽 끝 버튼이라 팝오버 오른쪽 끝을 버튼에 맞춰 화면 밖으로 넘치지 않게 합니다.
      expect(popover.classList).toContain('x-tooltip-float--bottom-end')
      expect(popover.style.display).toBe('none')
      await item.trigger('mouseenter')
      expect(popover.style.display).toBe('')
      await item.trigger('mouseleave')
      expect(popover.style.display).toBe('none')
      await item.trigger('focusin')
      expect(popover.style.display).toBe('')
      await item.trigger('focusout')
      expect(popover.style.display).toBe('none')
    }
    wrapper.unmount()
  })

  it('세션을 읽지 못하면 사용자 영역 없이 앱만 띄운다', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn<typeof fetch>(async () => new Response('', { status: 404 })),
    )
    const wrapper = mount(AppShell)
    await flushPromises()
    expect(wrapper.find('iframe').exists()).toBe(true)
    expect(wrapper.find('[aria-label="로그아웃"]').exists()).toBe(false)
    expect(document.title).toBe('GSCode | GS칼텍스')
    wrapper.unmount()
  })

  it('로그아웃하면 앱 주소의 세션을 끝내고 플랫폼 홈으로 간다', async () => {
    const replace = vi.fn<(url: string) => void>()
    const fetcher = vi.fn<typeof fetch>(async (url) =>
      url === '/_gscode/auth/logout' ? new Response(null, { status: 204 }) : json(SESSION),
    )
    vi.stubGlobal('fetch', fetcher)
    vi.stubGlobal('location', {
      ...window.location,
      origin: ORIGIN,
      pathname: '/',
      search: '',
      hash: '',
      replace,
    })
    const wrapper = mount(AppShell)
    await flushPromises()
    await wrapper.get('[aria-label="로그아웃"]').trigger('click')
    await flushPromises()
    expect(fetcher).toHaveBeenCalledWith(
      '/_gscode/auth/logout',
      expect.objectContaining({ method: 'POST' }),
    )
    expect(replace).toHaveBeenCalledWith('https://gscode.co.kr/')
    wrapper.unmount()
  })

  it('로그아웃에 실패하면 알리고 화면을 유지한다', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn<typeof fetch>(async (url) =>
        url === '/_gscode/auth/logout' ? new Response(null, { status: 403 }) : json(SESSION),
      ),
    )
    const wrapper = mount(AppShell)
    await flushPromises()
    await wrapper.get('[aria-label="로그아웃"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[role="alert"]').text()).toContain('로그아웃하지 못했습니다')
    expect(wrapper.find('iframe').exists()).toBe(true)
    wrapper.unmount()
  })
})
