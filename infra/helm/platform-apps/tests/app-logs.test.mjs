import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

// 앱 로그(LOG-01·INT-06, ADR 0036): 배포 플랫폼 → 운영 관리 내부 호출 JWT와 운영 관리 주소를 검사합니다.
const chart = fileURLToPath(new URL('../', import.meta.url))
const helm = process.env.HELM_BINARY || 'helm'
const secretName = 'gscode-deployment-ops-internal-v1'
const render = (...options) => execFileSync(helm, ['template', 'verification', chart, '--namespace', 'gscode',
  '--set-string', 'global.imageRegistry=registry.example.invalid', '--set-string', 'global.db.host=db.example.invalid', '--set', 'appDb.enabled=false',
  ...['auth', 'deploymentBackend', 'deploymentFrontend', 'opsBackend', 'opsFrontend']
    .flatMap((name) => ['--set-string', 'images.' + name + '.tag=verification']), ...options], {
  encoding: 'utf8', windowsHide: true, maxBuffer: 4 * 1024 * 1024,
}).replaceAll('\r\n', '\n')
const documents = (yaml) => yaml.split(/^---\s*$/m)
const resource = (yaml, kind, name) => {
  const result = documents(yaml).find((part) => part.includes('\nkind: ' + kind + '\n') &&
    part.includes('\nmetadata:\n  name: ' + name + '\n'))
  assert.ok(result, kind + '/' + name + ' 리소스가 필요합니다')
  return result
}
const tokenReference = (yaml) => yaml.match(/- name: DEPLOYMENT_OPS_INTERNAL_TOKEN\n\s+valueFrom:\n\s+secretKeyRef:\n\s+name: (\S+)\n\s+key: (\S+)/)?.slice(1)

test('운영 기본값은 SSM에 등록한 토큰을 켜고, 끄면 Secret을 만들지 않고 주입하지 않는다', () => {
  assert.ok(render().includes(secretName))
  const yaml = render('--set', 'deploymentOpsInternal.enabled=false')
  assert.ok(!yaml.includes(secretName))
  assert.ok(!yaml.includes('DEPLOYMENT_OPS_INTERNAL_TOKEN'))
})

test('켜면 같은 SSM JWT를 Secret 하나로 만들고 운영 관리·배포 플랫폼에만 같은 키를 주입한다', () => {
  const yaml = render('--set', 'deploymentOpsInternal.enabled=true')
  const external = resource(yaml, 'ExternalSecret', secretName)
  assert.match(external, /target:\n\s+name: gscode-deployment-ops-internal-v1/)
  assert.match(external, /secretKey: token\n\s+remoteRef:\n\s+key: \/gscode\/prod\/service-tokens\/deployment-ops-internal/)
  for (const name of ['ops-backend', 'deployment-backend']) {
    assert.deepEqual(tokenReference(resource(yaml, 'Deployment', name)), [secretName, 'token'])
  }
  assert.equal(tokenReference(resource(yaml, 'Deployment', 'auth')), undefined)
  // 반대 방향 토큰(ADR 0021)은 그대로 둡니다.
  assert.match(resource(yaml, 'Deployment', 'deployment-backend'), /- name: OPS_DEPLOYMENT_INTERNAL_TOKEN/)
})

test('Secret 이름과 SSM prefix를 바꿔도 두 백엔드의 참조가 같다', () => {
  const yaml = render('--set', 'deploymentOpsInternal.enabled=true', '--set-string', 'deploymentOpsInternal.secretName=logs-token-v2',
    '--set-string', 'global.ssmPrefix=/gscode/staging')
  assert.match(resource(yaml, 'ExternalSecret', 'logs-token-v2'), /key: \/gscode\/staging\/service-tokens\/deployment-ops-internal/)
  for (const name of ['ops-backend', 'deployment-backend']) {
    assert.deepEqual(tokenReference(resource(yaml, 'Deployment', name)), ['logs-token-v2', 'token'])
  }
})

test('배포 플랫폼은 클러스터 안 주소로 운영 관리를 부르고, 운영 관리 내부 API는 바깥 경로로 열지 않는다', () => {
  const yaml = render('--set', 'deploymentOpsInternal.enabled=true')
  assert.match(resource(yaml, 'Deployment', 'deployment-backend'), /- \{name: OPS_BASE_URL, value: "http:\/\/ops-backend:8080"\}/)
  for (const name of ['portal', 'admin', 'auth']) {
    const route = resource(yaml, 'HTTPRoute', name)
    assert.ok(!route.includes('/internal/v1/apps'), name)
    // 운영 관리 백엔드로 가는 /internal 경로는 지표 수집 대상 목록뿐입니다.
    for (const match of route.matchAll(/value: "(\/internal[^"]*)"\}\}\]\n\s+backendRefs: \[\{name: ops-backend/g)) {
      assert.equal(match[1], '/internal/v1/metrics/targets', name)
    }
  }
})
