import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { randomUUID } from 'node:crypto'
import { mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises'
import http from 'node:http'
import os from 'node:os'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { setTimeout as delay } from 'node:timers/promises'
import test from 'node:test'

// 배포 포털·운영 관리 Nginx 설정의 클릭재킹 방지 헤더(S15P31A406-553)와 보안 헤더(HSTS·nosniff·Referrer-Policy·CSP, S15P31A406-575)를 검증합니다.
// 각 설정을 실제 이미지와 같은 비루트 Nginx로 검사(nginx -t)하고 띄운 뒤, 화면 문서의 응답 헤더를 확인합니다.
// 만든 컨테이너는 끝나면 지웁니다. 공유 Kubernetes 리소스는 쓰지 않습니다.
const root = fileURLToPath(new URL('../../../../', import.meta.url))
const docker = process.env.DOCKER_BINARY || 'docker'
const nginxImage = 'public.ecr.aws/nginx/nginx-unprivileged:1.30.7-alpine'
const opsOrigin = 'https://admin.gscode.example'
const authOrigin = 'https://auth.gscode.example'
const portalOrigin = 'https://gscode.example'
const serviceBaseDomain = 'gscode.example'
const command = (args) => execFileSync(docker, args, { encoding: 'utf8', windowsHide: true })

const get = (port, target) =>
  new Promise((resolve, reject) => {
    http
      .get({ host: '127.0.0.1', port, path: target }, (response) => {
        const chunks = []
        response.on('data', (chunk) => chunks.push(chunk))
        response.on('end', () => resolve({ status: response.statusCode, headers: response.headers, body: Buffer.concat(chunks).toString('utf8') }))
      })
      .on('error', reject)
  })

/** 설정 하나를 검사하고 띄워 (포트, 정리 함수)를 돌려줍니다. */
async function start(t, name, config) {
  const directory = await mkdtemp(path.join(os.tmpdir(), 'gscode-frame-headers-'))
  t.after(() => rm(directory, { recursive: true, force: true }))
  await mkdir(path.join(directory, 'html/assets'), { recursive: true })
  await mkdir(path.join(directory, 'html/_gscode/shell/assets'), { recursive: true })
  await writeFile(path.join(directory, 'html/index.html'), '<!doctype html><title>spa</title>')
  await writeFile(path.join(directory, 'html/assets/app.js'), 'console.log(1)')
  await writeFile(path.join(directory, 'html/_gscode/shell/index.html'), '<!doctype html><title>shell</title>')
  await writeFile(path.join(directory, 'html/_gscode/shell/assets/app.js'), 'console.log(2)')
  await writeFile(path.join(directory, 'default.conf'), config)
  const mounts = [
    '-v', path.join(directory, 'default.conf') + ':/etc/nginx/conf.d/default.conf:ro',
    '-v', path.join(directory, 'html') + ':/usr/share/nginx/html:ro',
  ]
  // 실제 이미지처럼 설정 문법을 먼저 검사합니다.
  command(['run', '--rm', ...mounts, nginxImage, 'nginx', '-t'])
  const container = 'gscode-frame-headers-' + name + '-' + randomUUID().slice(0, 8)
  command(['run', '-d', '--name', container, '-p', '127.0.0.1::8080', ...mounts, nginxImage])
  t.after(() => command(['rm', '-f', container]))
  const port = Number(command(['port', container, '8080/tcp']).trim().split('\n')[0].split(':').pop())
  for (let attempt = 0; attempt < 50; attempt++) {
    try {
      if ((await get(port, '/healthz')).status === 200) return port
    } catch {
      // 시작 중
    }
    await delay(200)
  }
  throw new Error('Nginx 시작 실패: ' + command(['logs', container]))
}

/** Dockerfile의 sed처럼 자리표시자를 바꿉니다. 바꾼 뒤 자리표시자가 남으면 실패합니다. */
function render(template, values) {
  let config = template
  for (const [placeholder, value] of Object.entries(values)) {
    assert.ok(config.includes(placeholder), placeholder)
    config = config.replaceAll(placeholder, value)
  }
  assert.doesNotMatch(config, /__[A-Z_]+__/)
  return config
}

/** 모든 응답(화면·정적 파일·/healthz·오류)에 붙는 보안 헤더(S15P31A406-575)를 확인하고 CSP를 지시어별로 돌려줍니다. */
function securityHeadersOf(response, target) {
  assert.equal(response.headers['strict-transport-security'], 'max-age=31536000', target)
  assert.equal(response.headers['x-content-type-options'], 'nosniff', target)
  assert.equal(response.headers['referrer-policy'], 'strict-origin-when-cross-origin', target)
  const policy = response.headers['content-security-policy']
  assert.equal(typeof policy, 'string', target)
  return Object.fromEntries(
    policy.split(';').map((part) => {
      const [name, ...values] = part.trim().split(/\s+/)
      return [name, values.join(' ')]
    }),
  )
}

test('배포 포털: 모든 응답에 보안 헤더를 붙이고, 화면은 포털 자신의 프레임에서만, embed 화면은 운영 관리 출처에서도 열린다', async (t) => {
  // Dockerfile이 VITE_OPS_URL·VITE_AUTH_BASE_URL의 출처와 SERVICE_BASE_DOMAIN으로 자리표시자를 바꾼 설정을 이미지에 넣습니다. 테스트도 같은 방식으로 바꿉니다.
  const dockerfile = await readFile(path.join(root, 'deployment/frontend/Dockerfile'), 'utf8')
  assert.match(dockerfile, /new URL\(process\.env\.VITE_OPS_URL\)\.origin/)
  assert.match(dockerfile, /new URL\(process\.env\.VITE_AUTH_BASE_URL\)\.origin/)
  assert.match(dockerfile, /ARG SERVICE_BASE_DOMAIN=gscode\.co\.kr/)
  for (const placeholder of ['__OPS_ORIGIN__', '__AUTH_ORIGIN__', '__SERVICE_BASE_DOMAIN__'])
    assert.ok(dockerfile.includes(`-e "s|${placeholder}|`), placeholder)
  assert.match(dockerfile, /nginx\.conf > \/app\/nginx\.rendered\.conf/)
  assert.match(dockerfile, /COPY --from=build \/app\/nginx\.rendered\.conf \/etc\/nginx\/conf\.d\/default\.conf/)
  const template = await readFile(path.join(root, 'deployment/frontend/nginx.conf'), 'utf8')
  const port = await start(
    t,
    'portal',
    render(template, { __OPS_ORIGIN__: opsOrigin, __AUTH_ORIGIN__: authOrigin, __SERVICE_BASE_DOMAIN__: serviceBaseDomain }),
  )

  // 승인 심사·MCP 동의를 포함한 SPA 경로와 404 대신 index.html로 돌아가는 경로
  for (const target of ['/', '/index.html', '/approvals/1', '/oauth/consent?client_id=x', '/embed', '/no/such/page']) {
    const response = await get(port, target)
    assert.equal(response.status, 200, target)
    assert.equal(response.headers['x-frame-options'], 'SAMEORIGIN', target)
    assert.equal(response.headers['cache-control'], 'no-cache', target)
    const csp = securityHeadersOf(response, target)
    assert.equal(csp['frame-ancestors'], "'self'", target)
    assert.equal(csp['default-src'], "'self'", target)
    assert.equal(csp['script-src'], "'self'", target)
    assert.equal(csp['object-src'], "'none'", target)
    assert.equal(csp['base-uri'], "'self'", target)
    // 인증 서버 호출과 시작 도우미의 로컬 진행 확인, 앱 보기 iframe(공개·확인용 앱 주소)
    assert.equal(csp['connect-src'], `'self' ${authOrigin} http://127.0.0.1:*`, target)
    assert.equal(csp['frame-src'], `'self' ${authOrigin} *.${serviceBaseDomain}`, target)
    assert.equal(csp['img-src'], "'self' data: blob:", target)
    // AI 도구 연결 동의 폼은 인증 서버를 거쳐 AI 도구의 redirect_uri로 이동하므로 form-action으로 막지 않습니다.
    assert.equal(csp['form-action'], undefined, target)
  }

  // 운영 관리 서비스 상세의 앱 상세 탭(S15P31A406-497)이 여는 embed 화면
  for (const target of ['/embed/apps/7', '/embed/apps/7?tab=deployments']) {
    const response = await get(port, target)
    assert.equal(response.status, 200, target)
    assert.match(response.body, /<title>spa<\/title>/)
    assert.equal(securityHeadersOf(response, target)['frame-ancestors'], "'self' " + opsOrigin, target)
    assert.equal(response.headers['x-frame-options'], undefined, target)
    assert.equal(response.headers['cache-control'], 'no-cache', target)
  }
  // 경로 정리 뒤 embed 밖이면 embed 허용을 받지 않습니다.
  const escaped = await get(port, '/embed/../approvals/1')
  assert.equal(securityHeadersOf(escaped, 'escaped')['frame-ancestors'], "'self'")

  // 포털 주소로 직접 연 머리말 문서는 어떤 프레임에도 들어가지 않습니다(앱 주소에서는 정적 게이트웨이가 자기 헤더로 바꿉니다).
  const shell = await get(port, '/_gscode/shell/apps/sales')
  assert.match(shell.body, /<title>shell<\/title>/)
  assert.equal(shell.headers['x-frame-options'], 'DENY')
  assert.equal(shell.headers['cache-control'], 'no-store')
  assert.equal(securityHeadersOf(shell, 'shell')['frame-ancestors'], "'none'")

  // 해시가 붙은 정적 파일의 캐시 설정은 그대로이고, 보안 헤더도 붙습니다.
  for (const target of ['/assets/app.js', '/_gscode/shell/assets/app.js']) {
    const asset = await get(port, target)
    assert.equal(asset.status, 200, target)
    assert.equal(asset.headers['cache-control'], 'public, max-age=31536000, immutable', target)
    securityHeadersOf(asset, target)
  }

  // 상태 확인과 오류 응답에도 보안 헤더가 붙고, 오류 응답은 오래 캐시하지 않습니다.
  const health = await get(port, '/healthz')
  assert.equal(health.status, 200)
  assert.equal(health.body, 'ok')
  assert.equal(health.headers['cache-control'], undefined)
  assert.equal(securityHeadersOf(health, '/healthz')['frame-ancestors'], "'self'")
  for (const target of ['/assets/missing.js', '/_gscode/shell/assets/missing.js']) {
    const missing = await get(port, target)
    assert.equal(missing.status, 404, target)
    assert.equal(missing.headers['cache-control'], undefined, target)
    securityHeadersOf(missing, target)
  }
})

test('운영 관리: 모든 응답에 보안 헤더를 붙이고, 화면은 어떤 프레임에도 들어가지 않는다', async (t) => {
  const dockerfile = await readFile(path.join(root, 'ops/frontend/Dockerfile'), 'utf8')
  assert.match(dockerfile, /new URL\(process\.env\.VITE_AUTH_BASE_URL\)\.origin/)
  assert.match(dockerfile, /new URL\(process\.env\.VITE_PORTAL_URL\)\.origin/)
  for (const placeholder of ['__AUTH_ORIGIN__', '__PORTAL_ORIGIN__'])
    assert.ok(dockerfile.includes(`-e "s|${placeholder}|`), placeholder)
  assert.match(dockerfile, /COPY --from=build \/app\/nginx\.rendered\.conf \/etc\/nginx\/conf\.d\/default\.conf/)
  const template = await readFile(path.join(root, 'ops/frontend/nginx.conf'), 'utf8')
  const port = await start(t, 'ops', render(template, { __AUTH_ORIGIN__: authOrigin, __PORTAL_ORIGIN__: portalOrigin }))

  for (const target of ['/', '/services/1', '/users', '/no/such/page']) {
    const response = await get(port, target)
    assert.equal(response.status, 200, target)
    assert.equal(response.headers['x-frame-options'], 'DENY', target)
    assert.equal(response.headers['cache-control'], 'no-cache', target)
    const csp = securityHeadersOf(response, target)
    assert.equal(csp['frame-ancestors'], "'none'", target)
    assert.equal(csp['default-src'], "'self'", target)
    assert.equal(csp['script-src'], "'self'", target)
    assert.equal(csp['object-src'], "'none'", target)
    assert.equal(csp['base-uri'], "'self'", target)
    assert.equal(csp['form-action'], "'self'", target)
    assert.equal(csp['connect-src'], `'self' ${authOrigin}`, target)
    // 서비스 상세의 앱 상세 탭이 여는 배포 포털 embed 화면
    assert.equal(csp['frame-src'], portalOrigin, target)
  }

  const asset = await get(port, '/assets/app.js')
  assert.equal(asset.headers['cache-control'], 'public, max-age=31536000, immutable')
  assert.equal(asset.headers['x-frame-options'], 'DENY')
  securityHeadersOf(asset, '/assets/app.js')

  const health = await get(port, '/healthz')
  assert.equal(health.status, 200)
  assert.equal(health.headers['cache-control'], undefined)
  assert.equal(securityHeadersOf(health, '/healthz')['frame-ancestors'], "'none'")

  const missing = await get(port, '/assets/missing.js')
  assert.equal(missing.status, 404)
  assert.equal(missing.headers['cache-control'], undefined)
  securityHeadersOf(missing, '/assets/missing.js')
})
