import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

const chart = fileURLToPath(new URL('../', import.meta.url))
const render = () => execFileSync(process.env.HELM_BINARY || 'helm', [
  'template', 'verification', chart, '--namespace', 'gscode',
  '--set-string', 'global.imageRegistry=registry.example.invalid',
  '--set-string', 'global.db.host=db.example.invalid', '--set', 'appDb.enabled=false',
  ...['auth', 'deploymentBackend', 'deploymentFrontend', 'opsBackend', 'opsFrontend']
    .flatMap(name => ['--set-string', 'images.' + name + '.tag=verification']),
  '--show-only', 'templates/httproutes.yaml',
], { encoding: 'utf8', windowsHide: true }).replaceAll('\r\n', '\n')

test('설치기 준비·전송의 시간 제한과 기존 문의·관리자 SQL 제한을 함께 유지한다', () => {
  const yaml = render()
  const portal = yaml.split(/^---\s*$/m).find(part => part.includes('\nmetadata:\n  name: portal\n'))
  assert.ok(portal)
  const rules = [...portal.matchAll(/value: "([^"]+)"\}\}\]\n\s+backendRefs: \[\{name: ([\w-]+),[^\n]+\n(?:\s+timeouts: \{request: (\w+)\})?/g)]
    .map(([, path, service, timeout]) => ({ path, service, timeout }))
  assert.deepEqual(rules.filter(rule => rule.timeout), [
    { path: '/api/v1/plugins/gscode/download-tickets', service: 'deployment-backend', timeout: '65s' },
    { path: '/api/v1/plugins/gscode/installer', service: 'deployment-backend', timeout: '600s' },
    { path: '/api/v1/plugins/gscode/download', service: 'deployment-backend', timeout: '600s' },
    { path: '/api/v1/inquiries', service: 'deployment-backend', timeout: '300s' },
  ])
  assert.deepEqual(rules.find(rule => rule.path === '/api'), { path: '/api', service: 'deployment-backend', timeout: undefined })
  assert.deepEqual(rules.find(rule => rule.path === '/api/v1/notifications'), { path: '/api/v1/notifications', service: 'ops-backend', timeout: undefined })
  assert.equal([...yaml.matchAll(/timeouts:/g)].length, 5, '다운로드 3개와 기존 문의·관리자 SQL 각 1개만 조정한다')
})
