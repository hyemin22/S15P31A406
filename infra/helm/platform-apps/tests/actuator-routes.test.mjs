import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

// 모의해킹 L-01·L-03·L-05(S15P31A406-574): 백엔드 관리 엔드포인트(/actuator)는 플랫폼 주소 바깥에서 부르지 못하게
// 세 주소 모두 정적 게이트웨이의 404 안내(8081)로 보냅니다. k8s 프로브는 Pod 포트로 직접 부릅니다.
const chart = fileURLToPath(new URL('../', import.meta.url))
const helm = process.env.HELM_BINARY || 'helm'

const render = (...args) => execFileSync(helm, ['template', 'verification', chart, '--namespace', 'gscode',
  '--set-string', 'global.imageRegistry=registry.example.invalid', '--set-string', 'global.db.host=db.example.invalid', '--set', 'appDb.enabled=false',
  ...['auth', 'deploymentBackend', 'deploymentFrontend', 'opsBackend', 'opsFrontend']
    .flatMap((name) => ['--set-string', 'images.' + name + '.tag=verification']),
  ...args], {
  encoding: 'utf8', windowsHide: true, maxBuffer: 4 * 1024 * 1024,
}).replaceAll('\r\n', '\n')

const route = (yaml, name) => {
  const part = yaml.split(/^---\s*$/m).find((item) => item.includes('\nkind: HTTPRoute\n') &&
    item.includes('\nmetadata:\n  name: ' + name + '\n'))
  assert.ok(part, name + ' HTTPRoute가 필요합니다')
  return part
}

test('세 플랫폼 주소의 /actuator는 정적 게이트웨이 404 안내로 보낸다', () => {
  const yaml = render('--show-only', 'templates/httproutes.yaml')
  for (const name of ['portal', 'auth', 'admin']) {
    assert.match(route(yaml, name),
      /- matches: \[\{path: \{type: PathPrefix, value: "\/actuator"\}\}\]\n\s+backendRefs: \[\{name: static-gateway, namespace: [\w-]+, port: 8081\}\]/,
      name)
  }
})

test('백엔드 프로브는 Pod 포트의 상태 확인 경로를 그대로 쓴다', () => {
  const yaml = render('--show-only', 'templates/backends.yaml')
  const probes = [...yaml.matchAll(/(startup|readiness|liveness)Probe:\n\s+httpGet: \{path: ([^,]+), port: http\}/g)]
  assert.ok(probes.length >= 9, '세 백엔드의 프로브 세 가지가 필요합니다')
  for (const [, , path] of probes) assert.equal(path, '/actuator/health')
})
