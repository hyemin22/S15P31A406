import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

// 인증 서버 여러 pod(S15P31A406-599, ADR 0060). 로그인 진행 정보 JWE 쿠키의 키를 SSM에서 받아야만 pod를 늘릴 수 있습니다.
const chart = fileURLToPath(new URL('../', import.meta.url))
const helm = process.env.HELM_BINARY || 'helm'
const helmArgs = (...options) => ['template', 'verification', chart, '--namespace', 'gscode',
  '--set-string', 'global.imageRegistry=registry.example.invalid', '--set-string', 'global.db.host=db.example.invalid', '--set', 'appDb.enabled=false',
  ...['auth', 'deploymentBackend', 'deploymentFrontend', 'opsBackend', 'opsFrontend']
    .flatMap((name) => ['--set-string', 'images.' + name + '.tag=verification']), ...options]
const render = (...options) => execFileSync(helm, helmArgs(...options), {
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
const secretData = (part) => [...part.matchAll(/- secretKey: (\S+)\n\s+remoteRef:\n\s+key: (\S+)/g)].map((m) => [m[1], m[2]])
const keyOn = ['--set', 'secrets.auth.loginStateKey=true']
const threePods = ['--set', 'replicas.auth=3']
const keyOff = ['--set', 'secrets.auth.loginStateKey=false']

test('운영 기본값은 키를 읽고 auth pod 3개다(S15P31A406-609, SSM 등록 뒤 켬)', () => {
  const yaml = render()
  assert.match(required(yaml, 'Deployment', 'auth'), /\n {2}replicas: 3\n/)
  assert.ok(secretData(required(yaml, 'ExternalSecret', 'auth-env'))
    .some(([env, path]) => env === 'AUTH_LOGIN_STATE_KEY' && path === '/gscode/prod/auth/login-state-key'))
  assert.ok(required(yaml, 'PodDisruptionBudget', 'auth'))
})

test('키를 끄고 auth pod 1개로 두면 분산 배치·PodDisruptionBudget을 만들지 않는다', () => {
  const yaml = render(...keyOff, '--set', 'replicas.auth=1')
  const auth = required(yaml, 'Deployment', 'auth')
  assert.match(auth, /\n {2}replicas: 1\n/)
  assert.ok(!auth.includes('topologySpreadConstraints'))
  assert.equal(resource(yaml, 'PodDisruptionBudget', 'auth'), undefined)
  assert.ok(!yaml.includes('AUTH_LOGIN_STATE_KEY'))
  assert.ok(!yaml.includes('login-state'))
})

test('키 없이 auth pod를 늘리면 렌더링을 멈춘다(시작과 콜백이 다른 pod로 가면 로그인이 실패하므로)', () => {
  assert.throws(() => render(...keyOff, ...threePods), /replicas\.auth를 1보다 크게 두려면 secrets\.auth\.loginStateKey를 켜야 합니다/)
  assert.throws(() => render(...keyOff, '--set', 'replicas.auth=2'), /secrets\.auth\.loginStateKey/)
})

test('키를 켜면 auth-env가 SSM auth/login-state-key를 AUTH_LOGIN_STATE_KEY로 읽고 다른 앱에는 넣지 않는다', () => {
  const yaml = render(...keyOn, '--set-string', 'global.ssmPrefix=/gscode/staging')
  assert.ok(secretData(required(yaml, 'ExternalSecret', 'auth-env'))
    .some(([env, path]) => env === 'AUTH_LOGIN_STATE_KEY' && path === '/gscode/staging/auth/login-state-key'))
  for (const name of ['deployment-env', 'ops-env']) {
    assert.ok(!required(yaml, 'ExternalSecret', name).includes('login-state'), name)
  }
  // 키를 바꿀 때만 이전 키를 함께 읽습니다.
  assert.ok(!yaml.includes('AUTH_LOGIN_STATE_PREVIOUS_KEY'))
  const rotating = render(...keyOn, '--set', 'secrets.auth.loginStatePreviousKey=true')
  assert.ok(secretData(required(rotating, 'ExternalSecret', 'auth-env'))
    .some(([env, path]) => env === 'AUTH_LOGIN_STATE_PREVIOUS_KEY' && path === '/gscode/prod/auth/login-state-previous-key'))
})

test('키를 켜고 pod 3개로 두면 노드마다 나눠 배치하고 PodDisruptionBudget minAvailable 2를 만든다', () => {
  const yaml = render(...keyOn, ...threePods)
  const auth = required(yaml, 'Deployment', 'auth')
  assert.match(auth, /\n {2}replicas: 3\n/)
  assert.match(auth, /topologySpreadConstraints:\n\s+- maxSkew: 1\n\s+topologyKey: kubernetes\.io\/hostname\n\s+whenUnsatisfiable: DoNotSchedule\n\s+labelSelector:\n\s+matchLabels: \{app\.kubernetes\.io\/name: auth\}/)
  // 롤아웃은 같은 버전끼리만 세고, 여분 pod 없이 하나씩 바꿉니다(platform 노드가 최대일 때 멈추지 않게, S15P31A406-609).
  assert.match(auth, /matchLabelKeys: \[pod-template-hash\]/)
  assert.match(auth, /strategy:\n\s+type: RollingUpdate\n\s+rollingUpdate: \{maxSurge: 0, maxUnavailable: 1\}/)
  assert.match(auth, /requests:\n\s+cpu: 700m\n\s+memory: 512Mi/)
  const pdb = required(yaml, 'PodDisruptionBudget', 'auth')
  assert.match(pdb, /apiVersion: policy\/v1/)
  assert.match(pdb, /minAvailable: 2\n/)
  assert.match(pdb, /matchLabels: \{app\.kubernetes\.io\/name: auth\}/)
  // 다른 백엔드는 그대로 pod 1개이고 분산 배치·PDB가 없습니다.
  for (const name of ['deployment-backend', 'ops-backend']) {
    assert.ok(!required(yaml, 'Deployment', name).includes('topologySpreadConstraints'), name)
    assert.equal(resource(yaml, 'PodDisruptionBudget', name), undefined, name)
  }
  // pod 2개면 한 번에 하나만 내리도록 minAvailable 1입니다.
  assert.match(required(render(...keyOn, '--set', 'replicas.auth=2'), 'PodDisruptionBudget', 'auth'), /minAvailable: 1\n/)
})

test('auth CPU 요청은 계획 7.7의 목표 구성(700m), 메모리 요청은 실사용에 맞춘 512Mi이고 다른 백엔드는 그대로다', () => {
  const yaml = render()
  assert.match(required(yaml, 'Deployment', 'auth'), /resources:\n\s+limits:\n\s+memory: 1Gi\n\s+requests:\n\s+cpu: 700m\n\s+memory: 512Mi/)
  assert.match(required(yaml, 'Deployment', 'ops-backend'), /requests:\n\s+cpu: 100m\n\s+memory: 640Mi/)
})
