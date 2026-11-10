import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

// 배포 백엔드는 앱 DB SQL 콘솔 감사 기록의 요청 IP를 X-Forwarded-For 끝에서 앞단 프록시 수만큼 건너뛴 값으로 정합니다(S15P31A406-556).
// 운영 앞단은 ALB → Envoy 2단입니다(infra/k8s/eks/clienttrafficpolicy.yaml). 값이 빠지면 헤더를 보지 않아 Envoy 주소만 남습니다.
const chart = fileURLToPath(new URL('../', import.meta.url))
const helm = process.env.HELM_BINARY || 'helm'
const render = () => execFileSync(helm, ['template', 'verification', chart, '--namespace', 'gscode',
  '--set-string', 'global.imageRegistry=registry.example.invalid', '--set-string', 'global.db.host=db.example.invalid', '--set', 'appDb.enabled=false',
  ...['auth', 'deploymentBackend', 'deploymentFrontend', 'opsBackend', 'opsFrontend']
    .flatMap((name) => ['--set-string', 'images.' + name + '.tag=verification'])], {
  encoding: 'utf8', windowsHide: true, maxBuffer: 4 * 1024 * 1024,
}).replaceAll('\r\n', '\n')
const deployment = (yaml, name) => yaml.split(/^---\s*$/m).find((part) => part.includes('\nkind: Deployment\n') &&
  part.includes('\nmetadata:\n  name: ' + name + '\n'))

test('배포 백엔드는 앞단 프록시 2단(ALB·Envoy)을 믿는다', () => {
  const part = deployment(render(), 'deployment-backend')
  assert.ok(part, 'deployment-backend Deployment가 필요합니다')
  assert.match(part, /- \{name: TRUSTED_PROXY_HOPS, value: "2"\}/)
})
