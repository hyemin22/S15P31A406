import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

// 운영에서는 세 백엔드의 API 문서(/v3/api-docs, /swagger-ui)를 끕니다(S15P31A406-324). 앞단 경로가 바뀌어도 문서가 새지 않게 합니다.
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
const env = (part, key) => part.match(new RegExp('- \{name: ' + key + ', value: "([^"]*)"\}'))?.[1]

test('세 백엔드는 운영에서 API 문서와 Swagger UI를 끈다', () => {
  const yaml = render()
  for (const name of ['auth', 'deployment-backend', 'ops-backend']) {
    const part = deployment(yaml, name)
    assert.ok(part, name + ' Deployment가 필요합니다')
    // Spring 환경 변수 이름 규칙: 점은 _로 바꾸고 -는 지웁니다(springdoc.api-docs.enabled → SPRINGDOC_APIDOCS_ENABLED).
    assert.equal(env(part, 'SPRINGDOC_APIDOCS_ENABLED'), 'false', name)
    assert.equal(env(part, 'SPRINGDOC_SWAGGERUI_ENABLED'), 'false', name)
  }
})
