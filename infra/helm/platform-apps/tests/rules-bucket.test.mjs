import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

// 개발 규칙 묶음(ADR 0025): 배포 백엔드는 읽고 운영 관리 백엔드는 발행하므로 두 백엔드가 같은 버킷을 가리켜야 합니다.
const chart = fileURLToPath(new URL('../', import.meta.url))
const helm = process.env.HELM_BINARY || 'helm'
const render = () => execFileSync(helm, ['template', 'verification', chart, '--namespace', 'gscode',
  '--set-string', 'global.imageRegistry=registry.example.invalid', '--set-string', 'global.db.host=db.example.invalid', '--set', 'appDb.enabled=false',
  '--set-string', 'global.aws.guidesBucket=gscode-guides-example',
  ...['auth', 'deploymentBackend', 'deploymentFrontend', 'opsBackend', 'opsFrontend']
    .flatMap((name) => ['--set-string', 'images.' + name + '.tag=verification'])], {
  encoding: 'utf8', windowsHide: true, maxBuffer: 4 * 1024 * 1024,
}).replaceAll('\r\n', '\n')
const deployment = (yaml, name) => yaml.split(/^---\s*$/m).find((part) => part.includes('\nkind: Deployment\n') &&
  part.includes('\nmetadata:\n  name: ' + name + '\n'))
const env = (part, key) => part.match(new RegExp('- \\{name: ' + key + ', value: "([^"]*)"\\}'))?.[1]

test('배포·운영 관리 백엔드는 같은 규칙 버킷을 쓰고, 주소·키 없이 Pod Identity로 접근한다', () => {
  const yaml = render()
  for (const name of ['deployment-backend', 'ops-backend']) {
    const part = deployment(yaml, name)
    assert.ok(part, name + ' Deployment가 필요합니다')
    assert.equal(env(part, 'RULES_BUCKET'), 'gscode-guides-example')
    assert.ok(env(part, 'AWS_REGION'))
    assert.equal(env(part, 'RULES_ENDPOINT'), undefined)
    assert.equal(env(part, 'RULES_ACCESS_KEY'), undefined)
  }
})
