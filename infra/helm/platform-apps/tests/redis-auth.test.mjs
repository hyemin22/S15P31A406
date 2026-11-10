import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

// 인증 서버 Redis는 비밀번호(redis.auth.enabled)와 NetworkPolicy로 인증 서버만 쓰게 합니다(S15P31A406-547, 보안 점검 V4-EDGE-01).
const chart = fileURLToPath(new URL('../', import.meta.url))
const helm = process.env.HELM_BINARY || 'helm'
const render = (...options) => execFileSync(helm, ['template', 'verification', chart, '--namespace', 'gscode',
  '--set-string', 'global.imageRegistry=registry.example.invalid', '--set-string', 'global.db.host=db.example.invalid', '--set', 'appDb.enabled=false',
  ...['auth', 'deploymentBackend', 'deploymentFrontend', 'opsBackend', 'opsFrontend']
    .flatMap((name) => ['--set-string', 'images.' + name + '.tag=verification']), ...options], {
  encoding: 'utf8', windowsHide: true, maxBuffer: 4 * 1024 * 1024, stdio: ['ignore', 'pipe', 'pipe'],
}).replaceAll('\r\n', '\n')
const documents = (yaml) => yaml.split(/^---\s*$/m)
const resource = (yaml, kind, name) => documents(yaml).find((part) => part.includes('\nkind: ' + kind + '\n') &&
  part.includes('\nmetadata:\n  name: ' + name + '\n'))
const required = (yaml, kind, name) => {
  const result = resource(yaml, kind, name)
  assert.ok(result, kind + '/' + name + ' 리소스가 필요합니다')
  return result
}
const args = (part) => JSON.parse(part.match(/\n\s+args: (\[.*\])\n/)[1])
// 컨테이너 env에서 [이름, Secret 이름, 키]를 읽습니다.
const secretEnv = (part) => [...part.matchAll(/- name: (\S+)\n\s+valueFrom: \{secretKeyRef: \{name: (\S+), key: (\S+)\}\}/g)]
  .map((m) => [m[1], m[2], m[3]])
const on = ['--set', 'redis.auth.enabled=true']

test('비밀번호를 켜면 Redis가 Secret의 비밀번호를 requirepass로 받고 준비 상태 검사도 같은 비밀번호를 쓴다', () => {
  const redis = required(render(...on), 'Deployment', 'redis')
  const redisArgs = args(redis)
  assert.equal(redisArgs[redisArgs.indexOf('--requirepass') + 1], '$(REDIS_PASSWORD)')
  assert.deepEqual(secretEnv(redis), [
    ['REDIS_PASSWORD', 'redis-auth-v1', 'password'],
    ['REDISCLI_AUTH', 'redis-auth-v1', 'password'],
  ])
  // 기존 설정(저장하지 않음, 128mb, noeviction)은 그대로입니다.
  assert.deepEqual(redisArgs.slice(2), ['--save', '', '--appendonly', 'no', '--maxmemory', '128mb', '--maxmemory-policy', 'noeviction'])
})

test('비밀번호는 SSM auth/redis-password에서 만든 Secret 하나로 Redis와 인증 서버에만 넣는다', () => {
  const yaml = render(...on)
  const external = required(yaml, 'ExternalSecret', 'redis-auth-v1')
  assert.match(external, /kind: ClusterSecretStore\n\s+name: gscode-parameter-store/)
  assert.match(external, /target:\n\s+name: redis-auth-v1/)
  assert.match(external, /- secretKey: password\n\s+remoteRef:\n\s+key: \/gscode\/prod\/auth\/redis-password/)
  assert.deepEqual(secretEnv(required(yaml, 'Deployment', 'auth')).find(([name]) => name === 'AUTH_REDIS_PASSWORD'),
    ['AUTH_REDIS_PASSWORD', 'redis-auth-v1', 'password'])
  for (const name of ['deployment-backend', 'ops-backend', 'deployment-frontend', 'ops-frontend']) {
    const part = required(yaml, 'Deployment', name)
    assert.ok(!part.includes('redis-auth'), name + '에는 Redis 비밀번호를 넣지 않습니다')
    assert.ok(!part.includes('AUTH_REDIS_PASSWORD'), name)
  }
  // 인증 서버의 다른 비밀값 묶음(auth-env)에 섞지 않습니다.
  assert.ok(!required(yaml, 'ExternalSecret', 'auth-env').includes('redis-password'))
})

test('Secret 버전과 SSM prefix를 바꾸면 Redis와 인증 서버가 같은 Secret을 참조한다', () => {
  const yaml = render(...on, '--set-string', 'redis.auth.secretName=redis-auth-v2', '--set-string', 'global.ssmPrefix=/gscode/staging')
  assert.match(required(yaml, 'ExternalSecret', 'redis-auth-v2'), /key: \/gscode\/staging\/auth\/redis-password/)
  assert.ok(secretEnv(required(yaml, 'Deployment', 'redis')).every(([, secret]) => secret === 'redis-auth-v2'))
  assert.ok(secretEnv(required(yaml, 'Deployment', 'auth')).some(([name, secret]) => name === 'AUTH_REDIS_PASSWORD' && secret === 'redis-auth-v2'))
})

test('운영 기본값은 비밀번호를 켜서 ExternalSecret과 비밀번호 인자를 만든다', () => {
  const yaml = render()
  required(yaml, 'ExternalSecret', 'redis-auth-v1')
  assert.ok(args(required(yaml, 'Deployment', 'redis')).includes('--requirepass'))
  assert.ok(secretEnv(required(yaml, 'Deployment', 'auth')).some(([name]) => name === 'AUTH_REDIS_PASSWORD'))
})

test('끄면 ExternalSecret과 비밀번호 인자를 만들지 않는다', () => {
  const yaml = render('--set', 'redis.auth.enabled=false')
  assert.equal(resource(yaml, 'ExternalSecret', 'redis-auth-v1'), undefined)
  assert.ok(!yaml.includes('redis-password'))
  assert.ok(!yaml.includes('AUTH_REDIS_PASSWORD'))
  assert.ok(!args(required(yaml, 'Deployment', 'redis')).includes('--requirepass'))
})

test('NetworkPolicy는 비밀번호 설정과 관계없이 Redis 수신을 같은 Namespace의 인증 서버 pod 6379로만 제한한다', () => {
  for (const options of [['--set', 'redis.auth.enabled=false'], on]) {
    const policy = required(render(...options), 'NetworkPolicy', 'redis')
    assert.match(policy, /\nspec:\n  podSelector:\n    matchLabels: \{app\.kubernetes\.io\/name: redis\}\n  policyTypes: \[Ingress\]\n/)
    const ingress = policy.slice(policy.indexOf('  ingress:'))
    assert.equal([...ingress.matchAll(/- from:/g)].length, 1, '허용 규칙은 하나여야 합니다')
    assert.match(ingress, /- from:\n\s+- podSelector:\n\s+matchLabels: \{app\.kubernetes\.io\/name: auth\}\n\s+ports: \[\{protocol: TCP, port: 6379\}\]/)
    // Namespace 밖(사용자 앱 Namespace)이나 모든 주소를 허용하지 않습니다.
    assert.ok(!policy.includes('namespaceSelector'))
    assert.ok(!policy.includes('ipBlock'))
  }
})

test('인증 서버 pod 라벨이 NetworkPolicy 허용 대상과 같다', () => {
  const auth = required(render(), 'Deployment', 'auth')
  assert.match(auth, /template:\n\s+metadata:\n\s+labels: \{app\.kubernetes\.io\/name: auth\}/)
  assert.match(required(render(), 'Deployment', 'redis'), /template:\n\s+metadata:\n\s+labels: \{app\.kubernetes\.io\/name: redis\}/)
})
