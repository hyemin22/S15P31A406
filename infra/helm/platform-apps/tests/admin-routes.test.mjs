import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { readdirSync, readFileSync } from 'node:fs'
import { join } from 'node:path'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

// 운영 관리의 앱 관리·데이터 소스(S15P31A406-306)·템플릿 관리(S15P31A406-358)는 배포 플랫폼 API를 같은 출처로 부릅니다. 운영 관리 주소의 그 경로만
// deployment-backend로 보내고, 나머지 /api는 ops-backend로 둡니다.
const chart = fileURLToPath(new URL('../', import.meta.url))
const repo = fileURLToPath(new URL('../../../../', import.meta.url))
const helm = process.env.HELM_BINARY || 'helm'
const DEPLOYMENT_PATHS = ['/api/v1/admin/projects', '/api/v1/admin/data-sources', '/api/v1/data-sources',
  '/api/v1/admin/templates']

const render = () => execFileSync(helm, ['template', 'verification', chart, '--namespace', 'gscode',
  '--set-string', 'global.imageRegistry=registry.example.invalid', '--set-string', 'global.db.host=db.example.invalid',
  ...['auth', 'deploymentBackend', 'deploymentFrontend', 'opsBackend', 'opsFrontend']
    .flatMap((name) => ['--set-string', 'images.' + name + '.tag=verification']),
  '--show-only', 'templates/httproutes.yaml'], {
  encoding: 'utf8', windowsHide: true, maxBuffer: 4 * 1024 * 1024,
}).replaceAll('\r\n', '\n')

/** HTTPRoute 하나의 규칙을 [경로, 서비스] 순서대로 꺼냅니다. */
const rules = (yaml, name) => {
  const part = yaml.split(/^---\s*$/m).find((item) => item.includes('\nkind: HTTPRoute\n') &&
    item.includes('\nmetadata:\n  name: ' + name + '\n'))
  assert.ok(part, name + ' HTTPRoute가 필요합니다')
  return [...part.matchAll(/value: "([^"]+)"\}\}\]\n\s+backendRefs: \[\{name: ([\w-]+),/g)]
    .map(([, path, service]) => [path, service])
}

test('운영 관리 주소는 앱 관리·데이터 소스·템플릿 관리 API만 배포 플랫폼 백엔드로, 나머지 /api는 운영 관리 백엔드로 보낸다', () => {
  assert.deepEqual(rules(render(), 'admin'), [
    ...DEPLOYMENT_PATHS.map((path) => [path, 'deployment-backend']),
    // Prometheus의 앱 지표 수집 대상 목록(S15P31A406-313). /internal 가운데 이 경로만 엽니다.
    ['/internal/v1/metrics/targets', 'ops-backend'],
    ['/api', 'ops-backend'],
    ['/', 'ops-frontend'],
  ])
})

test('운영 관리 백엔드에는 배포 플랫폼으로 보내는 경로의 API가 없다', () => {
  const sources = (dir) => readdirSync(dir, { withFileTypes: true }).flatMap((entry) =>
    entry.isDirectory() ? sources(join(dir, entry.name)) : entry.name.endsWith('.kt') ? [join(dir, entry.name)] : [])
  const mappings = sources(join(repo, 'ops/backend/src/main/kotlin')).flatMap((file) =>
    [...readFileSync(file, 'utf8').matchAll(/@\w*Mapping\("([^"]*)"\)/g)].map(([, path]) => path))
  assert.ok(mappings.some((path) => path.startsWith('/api/v1/admin/')), '운영 관리 백엔드의 경로를 찾지 못했습니다')
  for (const path of DEPLOYMENT_PATHS) {
    assert.deepEqual(mappings.filter((mapping) => mapping.startsWith(path)), [], path)
  }
})

test('운영 관리 백엔드에 밖으로 여는 수집 대상 목록 API가 있다', () => {
  const controller = readFileSync(join(repo,
    'ops/backend/src/main/kotlin/kr/co/gscode/management/metrics/controller/MetricsTargetController.kt'), 'utf8')
  assert.match(controller, /@RequestMapping\("\/internal\/v1\/metrics"\)/)
  assert.match(controller, /@GetMapping\("\/targets"\)/)
})

test('운영 관리 개발 서버도 같은 경로를 배포 플랫폼 백엔드로 넘긴다', () => {
  const config = readFileSync(join(repo, 'ops/frontend/vite.config.ts'), 'utf8')
  for (const path of DEPLOYMENT_PATHS) assert.ok(config.includes(`'${path}'`), path)
})
