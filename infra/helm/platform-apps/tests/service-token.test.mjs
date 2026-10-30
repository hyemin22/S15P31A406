import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

const chart = fileURLToPath(new URL('../', import.meta.url))
const helm = process.env.HELM_BINARY || 'helm'
const secretName = 'gscode-ops-deployment-internal-v1'
const render = (...options) => execFileSync(helm, ['template', 'verification', chart, '--namespace', 'gscode',
  '--set-string', 'global.imageRegistry=registry.example.invalid', '--set-string', 'global.db.host=db.example.invalid', '--set', 'appDb.enabled=false',
  ...['auth', 'deploymentBackend', 'deploymentFrontend', 'opsBackend', 'opsFrontend']
    .flatMap((name) => ['--set-string', 'images.' + name + '.tag=verification']), ...options], {
  encoding: 'utf8', windowsHide: true, maxBuffer: 4 * 1024 * 1024,
}).replaceAll('\r\n', '\n')
// 기존 차트의 정해진 출력에서 리소스와 Secret 참조만 검사합니다.
const documents = (yaml) => yaml.split(/^---\s*$/m)
const resource = (yaml, kind, name) => {
  const result = documents(yaml).find((part) => part.includes('\nkind: ' + kind + '\n') &&
    part.includes('\nmetadata:\n  name: ' + name + '\n'))
  assert.ok(result, kind + '/' + name + ' 리소스가 필요합니다')
  return result
}
const tokenReference = (yaml) => yaml.match(/- name: OPS_DEPLOYMENT_INTERNAL_TOKEN\n\s+valueFrom:\n\s+secretKeyRef:\n\s+name: (\S+)\n\s+key: (\S+)/)?.slice(1)

test('끄면 내부 호출 Secret 생성과 환경변수 주입을 활성화하지 않는다', () => {
  const yaml = render('--set', 'opsDeploymentInternal.enabled=false')
  assert.ok(!yaml.includes(secretName))
  assert.ok(!yaml.includes('OPS_DEPLOYMENT_INTERNAL_TOKEN'))
  assert.match(resource(yaml, 'Deployment', 'ops-backend'), /replicas: 1/)
})

test('활성화하면 같은 SSM JWT를 Secret 하나로 만들고 두 백엔드에 같은 키를 주입한다', () => {
  const yaml = render('--set', 'opsDeploymentInternal.enabled=true')
  const external = resource(yaml, 'ExternalSecret', secretName)
  assert.match(external, /kind: ClusterSecretStore\n\s+name: gscode-parameter-store/)
  assert.match(external, /target:\n\s+name: gscode-ops-deployment-internal-v1/)
  assert.match(external, /secretKey: token\n\s+remoteRef:\n\s+key: \/gscode\/prod\/service-tokens\/ops-deployment-internal/)
  for (const name of ['ops-backend', 'deployment-backend']) {
    assert.deepEqual(tokenReference(resource(yaml, 'Deployment', name)), [secretName, 'token'])
  }
  assert.equal(tokenReference(resource(yaml, 'Deployment', 'auth')), undefined)
  assert.match(resource(yaml, 'Deployment', 'ops-backend'), /replicas: 1/)
  const portal = resource(yaml, 'HTTPRoute', 'portal')
  assert.ok(!portal.includes('/internal'))
})

test('운영 기본값은 내부 호출 Secret을 만들고 두 백엔드에 주입한다', () => {
  const yaml = render()
  assert.match(resource(yaml, 'ExternalSecret', secretName), /key: \/gscode\/prod\/service-tokens\/ops-deployment-internal/)
  for (const name of ['ops-backend', 'deployment-backend']) {
    assert.deepEqual(tokenReference(resource(yaml, 'Deployment', name)), [secretName, 'token'])
  }
  assert.equal(tokenReference(resource(yaml, 'Deployment', 'auth')), undefined)
})

test('Secret 버전과 환경별 SSM prefix를 바꿔도 두 백엔드의 참조가 일치한다', () => {
  const yaml = render('--set', 'opsDeploymentInternal.enabled=true', '--set-string', 'opsDeploymentInternal.secretName=ops-token-v2',
    '--set-string', 'global.ssmPrefix=/gscode/staging')
  assert.match(resource(yaml, 'ExternalSecret', 'ops-token-v2'), /key: \/gscode\/staging\/service-tokens\/ops-deployment-internal/)
  for (const name of ['ops-backend', 'deployment-backend']) {
    assert.deepEqual(tokenReference(resource(yaml, 'Deployment', name)), ['ops-token-v2', 'token'])
  }
})

test('포털 주소의 내 알림 경로만 운영 관리 백엔드로 보낸다', () => {
  const portal = resource(render(), 'HTTPRoute', 'portal')
  assert.match(portal, /value: "\/api\/v1\/notifications"\}\}\]\n\s+backendRefs: \[\{name: ops-backend, port: 8080\}\]/)
  assert.match(portal, /value: "\/api"\}\}\]\n\s+backendRefs: \[\{name: deployment-backend, port: 8080\}\]/)
})
