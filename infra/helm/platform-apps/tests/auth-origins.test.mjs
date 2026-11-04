import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

// 운영 인증 서버가 받는 프론트 출처(AUTH_ALLOWED_ORIGINS). 로컬 개발 출처는 S15P31A406-499에서 더했습니다.
const chart = fileURLToPath(new URL('../', import.meta.url))
const base = [
  'template', 'verification', chart, '--namespace', 'gscode',
  '--set-string', 'global.imageRegistry=registry.example.invalid',
  '--set-string', 'global.db.host=db.example.invalid', '--set', 'appDb.enabled=false',
  ...['auth', 'deploymentBackend', 'deploymentFrontend', 'opsBackend', 'opsFrontend']
    .flatMap((name) => ['--set-string', 'images.' + name + '.tag=verification']),
]
const helm = (...options) => execFileSync(process.env.HELM_BINARY || 'helm', [...base, ...options], {
  encoding: 'utf8', windowsHide: true, maxBuffer: 4 * 1024 * 1024, stdio: ['ignore', 'pipe', 'pipe'],
}).replaceAll('\r\n', '\n')
const authOrigins = (yaml) => yaml.match(/name: AUTH_ALLOWED_ORIGINS, value: "([^"]*)"/)?.[1]

test('기본값은 포털 · 운영 관리 다음에 로컬 개발 출처 local.gscode.co.kr:5173 · 5174를 붙인다', () => {
  assert.equal(
    authOrigins(helm()),
    'https://gscode.co.kr,https://admin.gscode.co.kr,https://local.gscode.co.kr:5173,https://local.gscode.co.kr:5174',
  )
})

test('로컬 개발 출처를 비우면 포털 · 운영 관리 두 출처만 받는다', () => {
  assert.equal(authOrigins(helm('--set', 'global.localDevOrigins=null')), 'https://gscode.co.kr,https://admin.gscode.co.kr')
})

test('경로 · http · 와일드카드가 섞인 출처는 렌더링을 멈춘다', () => {
  for (const origin of ['https://local.gscode.co.kr:5173/', 'http://local.gscode.co.kr:5173', 'https://*.gscode.co.kr']) {
    assert.throws(
      () => helm('--set-string', 'global.localDevOrigins[0]=' + origin),
      /global.localDevOrigins에는 경로 없는 https 출처만 넣습니다/,
    )
  }
})
