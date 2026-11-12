import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { readdirSync, readFileSync } from 'node:fs'
import { join } from 'node:path'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

// 운영 관리의 앱 관리·데이터 소스(S15P31A406-306)·템플릿 관리(S15P31A406-358)·서비스 상세의 앱 DB(S15P31A406-349)는 배포 플랫폼 API를 같은 출처로 부릅니다. 운영 관리 주소의 그 경로만
// deployment-backend로 보내고, 나머지 /api는 ops-backend로 둡니다.
const chart = fileURLToPath(new URL('../', import.meta.url))
const repo = fileURLToPath(new URL('../../../../', import.meta.url))
const helm = process.env.HELM_BINARY || 'helm'
const DEPLOYMENT_PATHS = ['/api/v1/admin/projects', '/api/v1/admin/data-sources', '/api/v1/data-sources',
  '/api/v1/admin/templates']

const render = () => execFileSync(helm, ['template', 'verification', chart, '--namespace', 'gscode',
  '--set-string', 'global.imageRegistry=registry.example.invalid', '--set-string', 'global.db.host=db.example.invalid', '--set', 'appDb.enabled=false',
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
    // 백엔드 관리 엔드포인트는 바깥에서 404 안내로 보냅니다(S15P31A406-574).
    ['/actuator', 'static-gateway'],
    ...DEPLOYMENT_PATHS.map((path) => [path, 'deployment-backend']),
    // Prometheus의 앱 지표 수집 대상 목록(S15P31A406-313). /internal 가운데 이 경로만 엽니다.
    ['/internal/v1/metrics/targets', 'ops-backend'],
    ['/api', 'ops-backend'],
    ['/', 'ops-frontend'],
  ])
})

test('관리자 SQL 콘솔(SQL-02)·공간 정리(ADB-03)가 60초까지 실행되도록 앱 관리 경로만 요청 시간 제한을 늘린다', () => {
  // S15P31A406-349. Envoy 기본 요청 시간 제한(15초)으로는 관리자 문장 시간 제한(60초)보다 먼저 끊깁니다.
  const yaml = render()
  const admin = yaml.split(/^---\s*$/m).find((item) => item.includes('\nmetadata:\n  name: admin\n'))
  const timeouts = [...admin.matchAll(/value: "([^"]+)"\}\}\]\n.*\n\s+timeouts: \{request: (\w+)\}/g)]
    .map(([, path, timeout]) => [path, timeout])
  assert.deepEqual(timeouts, [['/api/v1/admin/projects', '75s']])
  assert.equal([...admin.matchAll(/timeouts:/g)].length, 1, '다른 운영 관리 경로는 기본 시간 제한을 그대로 씁니다')
})

test('포털 문의 경로만 첨부(글 · 답마다 100MB)를 받도록 요청 시간 제한을 300초로 늘린다', () => {
  // S15P31A406-491. Envoy 기본 요청 시간 제한(15초)으로는 큰 첨부를 올리는 동안 끊깁니다.
  const portal = render().split(/^---\s*$/m).find((item) => item.includes('\nmetadata:\n  name: portal\n'))
  const timeouts = [...portal.matchAll(/value: "([^"]+)"\}\}\]\n.*\n\s+timeouts: \{request: (\w+)\}/g)]
    .map(([, path, timeout]) => [path, timeout])
  assert.deepEqual(timeouts.filter(([path]) => path.startsWith('/api/v1/inquiries')), [['/api/v1/inquiries', '300s']])
  assert.match(portal, /value: "\/api\/v1\/inquiries"\}\}\]\n\s+backendRefs: \[\{name: deployment-backend, port: 8080\}\]/)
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
