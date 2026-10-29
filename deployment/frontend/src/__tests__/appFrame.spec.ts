import { describe, expect, it } from 'vitest'
import { appFrameStatus, appFrameUrl, authServerOrigin } from '@/lib/appFrame'
import { portalReturnUrl, type ShellSession } from '@/app-shell/shell'
import type { ProjectDetail } from '@/api/project'

const session: ShellSession = {
  appName: '앱',
  memberName: '사용자',
  roleLabel: '현업자',
  homeUrl: 'https://gscode.co.kr/',
  preview: true,
}
describe('앱 프레임 경계', () => {
  it('운영 구조와 같은 로컬 도메인의 앱만 고정 포털 경로로 복귀한다', () => {
    const search = '?__gscode_portal=' + encodeURIComponent('/apps/5/view?environment=preview')
    for (const hostname of ['sales.gscode.localhost', 'sales.dev.gscode.localhost']) {
      expect(
        portalReturnUrl(
          { hostname, search },
          { ...session, homeUrl: 'https://gscode.localhost:5173/' },
        ),
      ).toBe('https://gscode.localhost:5173/apps/5/view?environment=preview')
      for (const homeUrl of [
        'https://admin.gscode.localhost:5174/',
        'https://gscode.localhost.evil.example:5173/',
      ]) {
        expect(portalReturnUrl({ hostname, search }, { ...session, homeUrl })).toBeNull()
      }
    }
  })
  it('스크립트·자격증명·포털과 같은 출처를 앱 주소로 받지 않는다', () => {
    for (const url of ['javascript:alert(1)', 'https://u:p@a.gscode.co.kr', 'https://gscode.co.kr'])
      expect(() =>
        appFrameUrl({ serviceUrl: url } as ProjectDetail, 'live', 'https://gscode.co.kr'),
      ).toThrow('앱 주소를 확인하지 못했습니다.')
  })
  it('현재 앱의 현재 iframe이 보낸 정해진 상태만 받는다', () => {
    const frame = {} as Window
    const event = {
      origin: 'https://app.gscode.co.kr',
      source: frame,
      data: { type: 'gscode:app-status', status: 401 },
    }
    expect(appFrameStatus(event, frame, event.origin)).toEqual({
      status: 401,
      loginRequired: false,
    })
    expect(appFrameStatus({ ...event, source: {} as Window }, frame, event.origin)).toBeNull()
    expect(
      appFrameStatus(
        { ...event, data: { type: 'gscode:app-status', status: 200 } },
        frame,
        event.origin,
      ),
    ).toBeNull()
  })
  it('인증 서버 출처의 사유 있는 401만 로그인 필요로 본다', () => {
    const frame = {} as Window
    const auth = 'https://auth.gscode.co.kr'
    const app = 'https://sales.dev.gscode.co.kr'
    const data = { type: 'gscode:app-status', status: 401, reason: 'login-required' }
    expect(appFrameStatus({ source: frame, origin: auth, data }, frame, app, auth)).toEqual({
      status: 401,
      loginRequired: true,
    })
    // 앱 코드는 앱 출처로만 보낼 수 있으므로 같은 내용이어도 로그인 필요가 아닙니다.
    expect(appFrameStatus({ source: frame, origin: app, data }, frame, app, auth)).toEqual({
      status: 401,
      loginRequired: false,
    })
    expect(
      appFrameStatus(
        { source: frame, origin: auth, data: { ...data, status: 403 } },
        frame,
        app,
        auth,
      ),
    ).toEqual({ status: 403, loginRequired: false })
    // 인증 서버 설정이 없으면 인증 서버 출처의 메시지를 받지 않습니다.
    expect(appFrameStatus({ source: frame, origin: auth, data }, frame, app)).toBeNull()
    expect(
      appFrameStatus({ source: frame, origin: 'https://evil.example', data }, frame, app, auth),
    ).toBeNull()
  })
  it('인증 서버 주소는 https 출처만 쓴다', () => {
    expect(authServerOrigin('https://auth.gscode.co.kr/api')).toBe('https://auth.gscode.co.kr')
    for (const value of ['', 'http://auth.gscode.co.kr', 'https://u:p@auth.gscode.co.kr', 'nope'])
      expect(authServerOrigin(value)).toBeNull()
  })
  it('로그인한 뒤 정해진 포털 앱 경로로만 돌아간다', () => {
    const search = '?__gscode_portal=' + encodeURIComponent('/apps/5/view?environment=preview')
    expect(portalReturnUrl({ hostname: 'sales.dev.gscode.co.kr', search }, session)).toBe(
      'https://gscode.co.kr/apps/5/view?environment=preview',
    )
    expect(portalReturnUrl({ hostname: 'sales.dev.gscode.co.kr', search }, null)).toBeNull()
    expect(
      portalReturnUrl(
        { hostname: 'sales.dev.gscode.co.kr', search },
        { ...session, homeUrl: 'https://evil.example/' },
      ),
    ).toBeNull()
    for (const path of [
      'https://evil.example/',
      '//evil.example/',
      '/login',
      '/apps/5/view?environment=preview&redirect=https://evil.example',
    ])
      expect(
        portalReturnUrl(
          {
            hostname: 'sales.dev.gscode.co.kr',
            search: '?__gscode_portal=' + encodeURIComponent(path),
          },
          session,
        ),
      ).toBeNull()
  })
  it('로컬 앱은 설정된 HTTPS localhost 포털에만 돌아간다', () => {
    const search = '?__gscode_portal=' + encodeURIComponent('/apps/5/view?environment=preview')
    expect(
      portalReturnUrl(
        { hostname: 'sales.dev.gscode.localhost', search },
        { ...session, homeUrl: 'https://localhost:5173/' },
      ),
    ).toBe('https://localhost:5173/apps/5/view?environment=preview')
    expect(
      portalReturnUrl(
        { hostname: 'sales.dev.gscode.co.kr', search },
        { ...session, homeUrl: 'https://localhost:5173/' },
      ),
    ).toBeNull()
  })
})
