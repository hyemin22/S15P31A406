import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

// 인증 서버 판정 비용 설정(S15P31A406-598, ADR 0059): 회원을 pod 메모리에 1초 두고(0s면 끔), 그만큼 줄어든 DB 조회에 맞춰 연결 풀을 10에서 5로 줄였습니다.
// pod마다 공용 RDS 연결을 풀 크기만큼 쓰므로 두 값(authDecision)이 인증 서버 환경 변수로만 들어가는지 확인합니다.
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
const env = (part, key) => part.match(new RegExp('- \\{name: ' + key + ', value: "([^"]*)"\\}'))?.[1]

test('인증 서버 회원 캐시는 기본 1s, DB 연결 풀은 기본 5이고 다른 백엔드에는 넣지 않는다', () => {
  const yaml = render()
  assert.equal(env(deployment(yaml, 'auth'), 'AUTH_MEMBER_CACHE_TTL'), '1s')
  assert.equal(env(deployment(yaml, 'auth'), 'AUTH_DB_POOL_SIZE'), '5')
  for (const name of ['deployment-backend', 'ops-backend']) {
    assert.equal(env(deployment(yaml, name), 'AUTH_MEMBER_CACHE_TTL'), undefined)
    assert.equal(env(deployment(yaml, name), 'AUTH_DB_POOL_SIZE'), undefined)
  }
})

test('캐시를 끄고(0s) 풀을 되돌리는 값이 그대로 들어간다', () => {
  const auth = deployment(render('--set-string', 'authDecision.memberCacheTtl=0s', '--set', 'authDecision.dbPoolSize=10'), 'auth')
  assert.equal(env(auth, 'AUTH_MEMBER_CACHE_TTL'), '0s')
  assert.equal(env(auth, 'AUTH_DB_POOL_SIZE'), '10')
})
