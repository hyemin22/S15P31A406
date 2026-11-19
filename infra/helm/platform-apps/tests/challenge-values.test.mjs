import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

// 챌린지 5,000명 측정 구성(values-challenge.yaml, S15P31A406-603)을 켜면 계획 7.7의 값만 바뀌고, 평상시 값은 그대로인지 봅니다.
const chart = fileURLToPath(new URL('../', import.meta.url))
const challengeValues = fileURLToPath(new URL('../values-challenge.yaml', import.meta.url))
const helm = process.env.HELM_BINARY || 'helm'
const render = (...options) => execFileSync(helm, ['template', 'verification', chart, '--namespace', 'gscode',
  '--set-string', 'global.imageRegistry=registry.example.invalid', '--set-string', 'global.db.host=db.example.invalid', '--set', 'appDb.enabled=false',
  ...['auth', 'deploymentBackend', 'deploymentFrontend', 'opsBackend', 'opsFrontend']
    .flatMap((name) => ['--set-string', 'images.' + name + '.tag=verification']), ...options], {
  encoding: 'utf8', windowsHide: true, maxBuffer: 4 * 1024 * 1024, stdio: ['ignore', 'pipe', 'pipe'],
}).replaceAll('\r\n', '\n')
const documents = (yaml) => yaml.split(/^---\s*$/m)
const required = (yaml, kind, name) => {
  const result = documents(yaml).find((part) => part.includes('\nkind: ' + kind + '\n') &&
    part.includes('\nmetadata:\n  name: ' + name + '\n'))
  assert.ok(result, kind + '/' + name + ' 리소스가 필요합니다')
  return result
}
const args = (part) => JSON.parse(part.match(/\n\s+args: (\[.*\])\n/)[1])
const replicas = (part) => Number(part.match(/\nspec:\n  replicas: (\d+)\n/)[1])
const memoryLimit = (part) => part.match(/limits:\n\s+memory: (\S+)\n/)[1]
const deployments = ['auth', 'deployment-backend', 'ops-backend', 'deployment-frontend', 'ops-frontend', 'redis']
const persistence = ['--save', '', '--appendonly', 'no']
const appendOnly = ['--save', '', '--appendonly', 'yes', '--appendfsync', 'everysec']
const memory = ['--maxmemory', '128mb', '--maxmemory-policy', 'noeviction']

test('평상시 값은 Redis를 저장하지 않고 인증 서버는 pod 3개, 나머지 플랫폼 앱은 1개다', () => {
  const yaml = render()
  const redis = required(yaml, 'Deployment', 'redis')
  assert.deepEqual(args(redis).slice(2), [...persistence, ...memory])
  assert.equal(memoryLimit(redis), '192Mi')
  for (const name of deployments) assert.equal(replicas(required(yaml, 'Deployment', name)), name === 'auth' ? 3 : 1, name)
})

test('챌린지 값을 더하면 운영 관리 백엔드 pod 2, Redis AOF(1초마다 기록)와 메모리 한도 384Mi만 바뀐다', () => {
  const normal = render()
  const yaml = render('-f', challengeValues)
  const redis = required(yaml, 'Deployment', 'redis')
  assert.deepEqual(args(redis), ['--requirepass', '$(REDIS_PASSWORD)', ...appendOnly, ...memory])
  assert.equal(memoryLimit(redis), '384Mi')
  // AOF는 /data(emptyDir)에 씁니다. 루트 파일 시스템은 읽기 전용 그대로입니다.
  assert.match(redis, /volumeMounts: \[\{name: data, mountPath: \/data\}\]/)
  assert.match(redis, /readOnlyRootFilesystem: true/)
  assert.equal(replicas(required(yaml, 'Deployment', 'ops-backend')), 2)
  // 인증 서버는 평상시 값(pod 3개, S15P31A406-609) 그대로입니다. 배포 백엔드는 계획대로 1개입니다.
  assert.equal(replicas(required(yaml, 'Deployment', 'auth')), 3)
  for (const name of ['deployment-backend', 'deployment-frontend', 'ops-frontend', 'redis']) {
    assert.equal(replicas(required(yaml, 'Deployment', name)), 1, name)
  }
  // 위 세 가지 말고는 렌더링 결과가 같습니다.
  const strip = (text) => text
    .replace(/\nspec:\n  replicas: \d+\n/g, '\nspec:\n  replicas: N\n')
    .replace(/"--appendonly", .*?"--maxmemory"/g, '"--appendonly" … "--maxmemory"')
    .replace(/memory: 384Mi/g, 'memory: 192Mi')
  assert.equal(strip(yaml), strip(normal))
})

test('비밀번호를 끈 환경에서도 챌린지 값은 같은 AOF 인자를 쓴다', () => {
  const redis = required(render('-f', challengeValues, '--set', 'redis.auth.enabled=false'), 'Deployment', 'redis')
  assert.deepEqual(args(redis), [...appendOnly, ...memory])
})
