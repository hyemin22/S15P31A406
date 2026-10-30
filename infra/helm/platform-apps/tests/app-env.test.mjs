import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

// 앱 환경 변수(ADR 0034): 배포 백엔드는 Parameter Store의 appEnvSsmPrefix 아래에 사용자 앱 값을 씁니다.
// 앱 차트의 ExternalSecret(gscode-app-parameter-store)이 같은 경로를 읽으므로 접두어가 같아야 하고,
// 플랫폼 비밀값 경로(ssmPrefix) 아래에 두지 않습니다.
const chart = fileURLToPath(new URL('../', import.meta.url))
const helm = process.env.HELM_BINARY || 'helm'
const render = (...args) => execFileSync(helm, ['template', 'verification', chart, '--namespace', 'gscode',
  '--set-string', 'global.imageRegistry=registry.example.invalid', '--set-string', 'global.db.host=db.example.invalid', '--set', 'appDb.enabled=false',
  ...['auth', 'deploymentBackend', 'deploymentFrontend', 'opsBackend', 'opsFrontend']
    .flatMap((name) => ['--set-string', 'images.' + name + '.tag=verification']), ...args], {
  encoding: 'utf8', windowsHide: true, maxBuffer: 4 * 1024 * 1024,
}).replaceAll('\r\n', '\n')
const deployment = (yaml, name) => yaml.split(/^---\s*$/m).find((part) => part.includes('\nkind: Deployment\n') &&
  part.includes('\nmetadata:\n  name: ' + name + '\n'))
const env = (part, key) => part.match(new RegExp('- \{name: ' + key + ', value: "([^"]*)"\}'))?.[1]

test('배포 백엔드만 앱 환경 변수 경로를 받고, 경로는 플랫폼 비밀값 경로 밖이다', () => {
  const yaml = render()
  const prefix = env(deployment(yaml, 'deployment-backend'), 'APP_ENV_SSM_PREFIX')
  assert.equal(prefix, '/gscode-apps/prod')
  assert.ok(!prefix.startsWith('/gscode/prod/'))
  assert.equal(env(deployment(yaml, 'ops-backend'), 'APP_ENV_SSM_PREFIX'), undefined)
  assert.equal(env(deployment(yaml, 'auth'), 'APP_ENV_SSM_PREFIX'), undefined)

  const other = render('--set-string', 'global.ssmPrefix=/gscode/stage', '--set-string', 'global.appEnvSsmPrefix=/gscode-apps/stage')
  assert.equal(env(deployment(other, 'deployment-backend'), 'APP_ENV_SSM_PREFIX'), '/gscode-apps/stage')
})
