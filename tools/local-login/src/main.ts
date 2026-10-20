import './style.css'

import { decodeAccessToken, formatRemaining, type AccessClaims } from './token'

// 인증 서버 연결 방식은 docs/wiki/03-conventions/auth-sso-development.md의 프론트 예시를 따릅니다.
// 액세스 토큰은 메모리에만 두므로 새로고침하면 "토큰 재발급"을 다시 누릅니다.
const authBaseUrl = import.meta.env.VITE_AUTH_BASE_URL || 'https://localhost:8082'
const deploymentApiUrl = import.meta.env.VITE_DEPLOYMENT_API_URL || 'http://localhost:8080'
const opsApiUrl = import.meta.env.VITE_OPS_API_URL || 'http://localhost:8081'

const buttons = {
  login: element<HTMLButtonElement>('login'),
  refresh: element<HTMLButtonElement>('refresh'),
  logout: element<HTMLButtonElement>('logout'),
  copy: element<HTMLButtonElement>('copy'),
}
const message = element('message')

let accessToken: string | null = null
let claims: AccessClaims | null = null

element<HTMLAnchorElement>('deployment-swagger').href = `${deploymentApiUrl}/swagger-ui.html`
element<HTMLAnchorElement>('ops-swagger').href = `${opsApiUrl}/swagger-ui.html`

buttons.login.addEventListener('click', () => {
  // fetch가 아니라 브라우저 이동으로 SAML 로그인을 시작합니다.
  window.location.assign(`${authBaseUrl}/api/v1/auth/sso/login`)
})
buttons.refresh.addEventListener('click', () => void refresh())
buttons.logout.addEventListener('click', () => void logout())
buttons.copy.addEventListener('click', () => void copyToken())

// 로그인에 성공하면 인증 서버가 /callback으로 보냅니다. 주소를 정리하고 첫 액세스 토큰을 받습니다.
if (window.location.pathname === '/callback') {
  window.history.replaceState(null, '', '/')
  void refresh()
}
setInterval(render, 1000)
render()

async function refresh(): Promise<void> {
  await run('토큰을 받는 중입니다.', async () => {
    const response = await authPost('/api/v1/auth/refresh')
    if (!response.ok) {
      clearToken()
      return `토큰을 받지 못했습니다(${response.status}). 로그인을 다시 합니다.`
    }
    const { data } = (await response.json()) as { data: { accessToken: string } }
    accessToken = data.accessToken
    claims = decodeAccessToken(data.accessToken)
    return '토큰을 받았습니다.'
  })
}

async function logout(): Promise<void> {
  await run('로그아웃하는 중입니다.', async () => {
    const response = await authPost('/api/v1/auth/logout')
    if (!response.ok) return `로그아웃하지 못했습니다(${response.status}).`
    clearToken()
    return '로그아웃했습니다. 기존 토큰은 인증 서버에서 더 이상 쓸 수 없습니다.'
  })
}

async function copyToken(): Promise<void> {
  if (!accessToken) return
  await navigator.clipboard.writeText(accessToken)
  message.textContent = '토큰을 복사했습니다.'
}

// refresh/logout은 리프레시 쿠키와 CSRF 헤더로 호출하고, 오래된 Bearer를 붙이지 않습니다.
function authPost(path: string): Promise<Response> {
  return fetch(`${authBaseUrl}${path}`, {
    method: 'POST',
    credentials: 'include',
    headers: { 'X-CSRF-Protection': '1' },
  })
}

// 같은 리프레시 토큰을 동시에 쓰면 인증 서버가 재사용으로 보고 세션을 폐기하므로, 요청은 한 번에 하나만 보냅니다.
async function run(pending: string, action: () => Promise<string>): Promise<void> {
  setBusy(true)
  message.textContent = pending
  try {
    message.textContent = await action()
  } catch (error) {
    message.textContent = `요청에 실패했습니다. 인증 서버가 켜져 있는지 확인합니다. (${String(error)})`
  } finally {
    setBusy(false)
    render()
  }
}

function setBusy(busy: boolean): void {
  buttons.login.disabled = busy
  buttons.refresh.disabled = busy
  buttons.logout.disabled = busy
}

function clearToken(): void {
  accessToken = null
  claims = null
}

function render(): void {
  element('token').hidden = claims === null
  if (!claims) return
  element('member-id').textContent = claims.memberId
  element('roles').textContent = claims.roles.join(', ')
  element('session-id').textContent = claims.sessionId
  element('expires').textContent =
    `${claims.expiresAt.toLocaleString('ko-KR')} (${formatRemaining(claims.expiresAt)})`
}

function element<T extends HTMLElement = HTMLElement>(id: string): T {
  const found = document.getElementById(id)
  if (!found) throw new Error(`#${id} 요소가 없습니다.`)
  return found as T
}
