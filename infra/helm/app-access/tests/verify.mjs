import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { randomUUID } from 'node:crypto'
import { readFile, writeFile, mkdtemp, unlink, rmdir } from 'node:fs/promises'
import http from 'node:http'
import os from 'node:os'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { setTimeout as delay } from 'node:timers/promises'
import test from 'node:test'

const chart = fileURLToPath(new URL('../', import.meta.url))
const helm = process.env.HELM_BINARY || 'helm'
const docker = process.env.DOCKER_BINARY || 'docker'
// Envoy Gateway 1.9.2의 기본 프록시와 같은 버전입니다.
const image = 'envoyproxy/envoy:distroless-v1.39.1'
const command = (binary, args) =>
  execFileSync(binary, args, { encoding: 'utf8', maxBuffer: 8 * 1024 * 1024, windowsHide: true }).replace(/\r\n/g, '\n')
const render = (origin, environment = 'development') =>
  command(helm, ['template', 'verification', chart, '--set', 'domain=sales', '--set', 'backend.name=app',
    '--set-string', 'platformOrigin=' + origin, '--set', 'environment=' + environment])
const document = (yaml, kind) => {
  const result = yaml.split(/^---\s*$/m).find((part) => part.includes('\nkind: ' + kind + '\n'))
  assert.ok(result, kind + ' 리소스가 필요합니다')
  return result
}

test('앱 콘텐츠는 같은 출처와 지정된 포털에서만 프레임으로 열린다', () => {
  for (const origin of ['', 'https://localhost:5173']) {
    const route = document(render(origin), 'HTTPRoute')
    assert.match(route, /remove: \[X-Frame-Options\]/)
    assert.ok(route.includes(`frame-ancestors 'self' ${origin || 'https://gscode.co.kr'}`))
    assert.match(route, /add:\s*\n\s*- \{ name: Content-Security-Policy/)
  }
  for (const origin of ['https://*.example.invalid', 'http://portal.example.invalid', 'https://portal.example.invalid/path']) {
    assert.throws(() => render(origin), /Command failed/)
  }
})

test('인증 NetworkPolicy는 Service 포트가 아니라 기본 Pod 수신 포트를 허용한다', async () => {
  const policy = await readFile(new URL('../../../kubernetes/app-access/network-policy.yaml', import.meta.url), 'utf8')
  const authPolicy = policy.split(/^---\s*$/m).find((part) => part.includes('name: auth-only-through-envoy'))
  assert.ok(authPolicy)
  const production = await readFile(new URL('../../../../auth/src/main/resources/application-prod.properties', import.meta.url), 'utf8')
  const port = production.match(/^server\.port=(\d+)\r?$/m)?.[1]
  assert.ok(port)
  assert.match(authPolicy, new RegExp('protocol: TCP, port: ' + port + '\\s*}'))
  const dockerfile = await readFile(new URL('../../../../auth/Dockerfile', import.meta.url), 'utf8')
  assert.match(dockerfile, new RegExp('^EXPOSE ' + port + '\\r?$', 'm'))
})
const setting = (yaml, name) => {
  const match = yaml.match(new RegExp('^\\s*(?:- )?' + name + ': (.+)$', 'm'))
  assert.ok(match, name + ' 설정이 필요합니다')
  return match[1]
}
// 정해진 차트 출력에서 필요한 값만 읽습니다. 임의 YAML 파서를 구현하지 않습니다.
function configuration(yaml, port) {
  const security = document(yaml, 'SecurityPolicy')
  const headers = (name) => setting(security, name).slice(1, -1).split(',').map((value) => value.trim())
  const requestHeaders = headers('headersToExtAuth')
  const backendHeaders = headers('headersToBackend')
  assert.match(security, /name: verification-content/)
  assert.ok(requestHeaders.includes('Authorization'), '서비스 토큰은 인증 서버에 전달해야 합니다')
  for (const name of ['Cookie', 'Origin', 'Sec-Fetch-Mode', 'Sec-Fetch-Dest', 'Accept']) {
    assert.ok(requestHeaders.includes(name), name + '은 인증·문서 판별을 위해 전달해야 합니다')
  }
  for (const name of ['Cookie', 'Authorization', 'X-GSCode-Member-Id']) {
    assert.ok(backendHeaders.includes(name), name + '은 인증 서버의 정리된 값으로 덮어써야 합니다')
  }
  const policy = document(yaml, 'BackendTrafficPolicy')
  const configMap = document(yaml, 'ConfigMap')
  assert.equal(setting(security, 'failOpen'), 'false')
  assert.equal(setting(security, 'statusOnError'), '503')
  assert.equal(setting(policy, 'source'), 'Local')
  assert.equal(setting(policy, 'statusCode'), '503')
  assert.match(policy, /value: 503/)
  assert.match(policy, /name: verification-content/)
  assert.match(policy, /name: verification-auth-error-page/)
  const bodyBlock = configMap.split('  response.body: |-\n')[1]
  assert.ok(bodyBlock, '자체 포함 503 HTML이 필요합니다')
  const body = bodyBlock.split('\n').map((line) => line.replace(/^    /, '')).join('\n').trim()
  assert.ok(!body.includes('__GSCODE_'), '생성물 placeholder가 남아 있습니다')
  const responseHeaders = [...policy.matchAll(/- name: ([A-Za-z-]+)\r?\n\s+value: (.+)/g)]
    .map(([, key, value]) => ({
      header: { key, value: value.startsWith('"') ? JSON.parse(value) : value },
      append_action: 'OVERWRITE_IF_EXISTS_OR_ADD',
    }))
  const predicate = (name, type, value) => ({
    single_predicate: {
      input: { name, typed_config: { '@type': 'type.googleapis.com/envoy.type.matcher.v3.' + type } },
      value_match: { exact: value },
    },
  })
  // Gateway 1.9.2의 custom_response.go가 Local + 상태 코드 규칙을 변환하는 형태입니다.
  const customResponse = {
    name: 'envoy.filters.http.custom_response',
    typed_config: {
      '@type': 'type.googleapis.com/envoy.extensions.filters.http.custom_response.v3.CustomResponse',
      custom_response_matcher: { matcher_list: { matchers: [{
        predicate: { and_matcher: { predicate: [
          predicate('http-response-status-code-match-input', 'HttpResponseStatusCodeMatchInput', '503'),
          predicate('http-response-local-reply-match-input', 'HttpResponseLocalReplyMatchInput', 'true'),
        ] } },
        on_match: { action: {
          name: 'auth-unavailable',
          typed_config: {
            '@type': 'type.googleapis.com/envoy.extensions.http.custom_response.local_response_policy.v3.LocalResponsePolicy',
            status_code: 503,
            body_format: { text_format: body },
            response_headers_to_add: [
              { header: { key: 'Content-Type', value: setting(policy, 'contentType') },
                append_action: 'OVERWRITE_IF_EXISTS_OR_ADD' },
              ...responseHeaders,
            ],
          },
        } },
      }] } },
    },
  }
  const extAuth = {
    name: 'envoy.filters.http.ext_authz',
    typed_config: {
      '@type': 'type.googleapis.com/envoy.extensions.filters.http.ext_authz.v3.ExtAuthz',
      failure_mode_allow: false,
      status_on_error: { code: 'ServiceUnavailable' },
      http_service: {
        server_uri: { uri: 'http://host.docker.internal:' + port, cluster: 'auth', timeout: setting(security, 'timeout') },
        path_prefix: '/internal/v1/app-access/check',
        authorization_request: {
          allowed_headers: { patterns: requestHeaders.map((exact) => ({ exact, ignore_case: true })) },
        },
        authorization_response: {
          allowed_upstream_headers: { patterns: backendHeaders.map((exact) => ({ exact, ignore_case: true })) },
        },
      },
    },
  }
  const cluster = (name) => ({
    name, type: 'STRICT_DNS', connect_timeout: '1s',
    load_assignment: { cluster_name: name, endpoints: [{
      lb_endpoints: [{ endpoint: { address: { socket_address: { address: 'host.docker.internal', port_value: port } } } }],
    }] },
  })
  return {
    static_resources: {
      listeners: [{
        name: 'app', address: { socket_address: { address: '0.0.0.0', port_value: 8080 } },
        filter_chains: [{ filters: [{
          name: 'envoy.filters.network.http_connection_manager',
          typed_config: {
            '@type': 'type.googleapis.com/envoy.extensions.filters.network.http_connection_manager.v3.HttpConnectionManager',
            stat_prefix: 'test', codec_type: 'AUTO',
            route_config: { name: 'app', virtual_hosts: [{
              name: 'app', domains: ['*'], routes: [{ match: { prefix: '/' }, route: { cluster: 'app' } }],
            }] },
            http_filters: [customResponse, extAuth, {
              name: 'envoy.filters.http.router',
              typed_config: { '@type': 'type.googleapis.com/envoy.extensions.filters.http.router.v3.Router' },
            }],
          },
        }] }],
      }],
      clusters: [cluster('auth'), cluster('app')],
    },
  }
}

test('인증 장애는 공통 503, 권한 거부와 앱 자체 오류는 원래 응답을 유지한다', async (t) => {
  let mode = 'allow'
  let receivedAuthHeaders
  let receivedAuthMethod
  let receivedAuthPath
  let receivedAppHeaders
  let appRequests = 0
  const server = http.createServer((request, response) => {
    if (request.url.startsWith('/internal/v1/app-access/check')) {
      receivedAuthHeaders = request.headers
      receivedAuthMethod = request.method
      receivedAuthPath = request.url
      if (mode === 'disconnect') return request.socket.destroy()
      if (mode === 'service') {
        response.setHeader('Authorization', '')
        response.setHeader('Cookie', 'preference=dark')
        response.setHeader('X-GSCode-Member-Id', '')
      }
      response.statusCode = mode === 'unauthenticated' ? 401 : mode === 'deny' ? 403 : mode === 'auth-error' ? 503 : 200
      response.end(mode === 'deny' ? 'permission-denied' : 'auth-response')
    } else {
      receivedAppHeaders = request.headers
      appRequests++
      response.statusCode = mode === 'app-error' ? 503 : 200
      response.end(mode === 'app-error' ? 'application-maintenance' : 'application-ok')
    }
  })
  await new Promise((resolve) => server.listen(0, '0.0.0.0', resolve))
  const directory = await mkdtemp(path.join(os.tmpdir(), 'gscode-app-access-'))
  const configFile = path.join(directory, 'envoy.json')
  const name = 'gscode-access-test-' + randomUUID()
  let created = false
  try {
    const yaml = render('https://platform.example.invalid')
    for (const environment of ['development', 'public']) {
      const rendered = render('https://platform.example.invalid', environment)
      const hostname = environment === 'development' ? 'sales.dev.gscode.co.kr' : 'sales.gscode.co.kr'
      assert.ok(rendered.includes('hostnames: ["' + hostname + '"]'))
      assert.ok(!rendered.includes('value: /actuator'), 'actuator도 content 외부 인증을 거쳐야 합니다')
      configuration(rendered, server.address().port)
    }
    assert.match(document(render(''), 'ConfigMap'), /https:\/\/gscode.co.kr\//)
    await writeFile(configFile, JSON.stringify(configuration(yaml, server.address().port)))
    command(docker, ['create', '--name', name, '-p', '127.0.0.1::8080',
      '--mount', 'type=bind,source=' + directory + ',target=/etc/envoy,readonly',
      image, '-c', '/etc/envoy/envoy.json', '--concurrency', '1', '--log-level', 'error'])
    created = true
    command(docker, ['start', name])
    const address = command(docker, ['port', name, '8080/tcp']).trim()
    const url = 'http://' + address + '/'
    let ready = false
    for (let attempt = 0; attempt < 100; attempt++) {
      try {
        const response = await fetch(url, { signal: AbortSignal.timeout(1000) })
        if (response.status === 200) { ready = true; break }
      } catch {}
      await delay(100)
    }
    if (!ready) throw new Error('Envoy 시작 실패: ' + command(docker, ['logs', name]))
    await t.test('정상 인증은 앱에 전달한다', async () => {
      assert.equal(await (await fetch(url)).text(), 'application-ok')
    })
    await t.test('문서 요청의 메서드·Host·Fetch Metadata를 인증 서버에 전달한다', async () => {
      const status = await new Promise((resolve, reject) => {
        // Node fetch가 Sec-Fetch-Mode를 덮어쓰지 않도록 HTTP 클라이언트로 브라우저 헤더를 재현합니다.
        const request = http.get(url + 'dashboard', { headers: {
          Host: 'sales.dev.gscode.co.kr',
          'Sec-Fetch-Mode': 'navigate',
          'Sec-Fetch-Dest': 'document',
        } }, (response) => {
          response.resume()
          response.on('end', () => resolve(response.statusCode))
        })
        request.setTimeout(5000, () => request.destroy(new Error('문서 헤더 검증 시간 초과')))
        request.on('error', reject)
      })
      assert.equal(status, 200)
      assert.equal(receivedAuthMethod, 'GET')
      assert.equal(receivedAuthPath, '/internal/v1/app-access/check/dashboard')
      assert.equal(receivedAuthHeaders.host, 'sales.dev.gscode.co.kr')
      assert.equal(receivedAuthHeaders['sec-fetch-mode'], 'navigate')
      assert.equal(receivedAuthHeaders['sec-fetch-dest'], 'document')
    })
    await t.test('서비스 토큰은 인증 서버에 전달하고 앱에는 정리된 자격 증명만 전달한다', async () => {
      mode = 'service'
      const response = await fetch(url + 'actuator/health', { headers: {
        Authorization: 'Bearer synthetic-service-token',
        Cookie: '__Host-gscode_refresh=synthetic-refresh; preference=dark',
        'X-GSCode-Member-Id': '999',
      } })
      assert.equal(response.status, 200)
      assert.equal(receivedAuthHeaders.authorization, 'Bearer synthetic-service-token')
      assert.match(receivedAuthHeaders.cookie, /__Host-gscode_refresh=synthetic-refresh/)
      assert.ok(!receivedAppHeaders.authorization)
      assert.equal(receivedAppHeaders.cookie, 'preference=dark')
      assert.ok(!receivedAppHeaders['x-gscode-member-id'])
    })
    await t.test('인증 서버의 서비스 인증 거부는 앱에 전달하지 않고 401을 유지한다', async () => {
      mode = 'unauthenticated'
      const before = appRequests
      for (const path of ['actuator/health', 'actuator/prometheus']) {
        const response = await fetch(url + path, { redirect: 'manual' })
        assert.equal(response.status, 401)
        assert.equal(response.headers.get('location'), null)
      }
      assert.equal(appRequests, before)
    })
    for (const failure of ['auth-error', 'disconnect']) {
      await t.test(failure + '는 인증 서버 없이 공통 503 화면을 응답한다', async () => {
        mode = failure
        const response = await fetch(url)
        const html = await response.text()
        assert.equal(response.status, 503)
        assert.match(response.headers.get('content-type'), /text\/html/)
        assert.equal(response.headers.get('cache-control'), 'no-store')
        assert.equal(response.headers.get('referrer-policy'), 'no-referrer')
        assert.match(response.headers.get('content-security-policy'), /default-src 'none'/)
        assert.match(html, /error-numeral">503/)
        assert.match(html, /href="https:\/\/platform.example.invalid\/"/)
        assert.ok(!html.includes('%%'), 'CSS %는 포맷 처리 후 원래 문자로 돌아와야 합니다')
        assert.ok(!html.includes('__GSCODE_'))
        const expected = (await readFile(new URL('../../../../auth/src/main/resources/app-errors/503.html', import.meta.url), 'utf8'))
          .replace('__GSCODE_ERROR_CSS__', await readFile(new URL('../../../../auth/src/main/resources/app-errors/error.css', import.meta.url), 'utf8'))
          .replaceAll('__GSCODE_HOME_URL__', 'https://platform.example.invalid/')
        assert.equal(html.trim(), expected.trim())
      })
    }
    await t.test('권한 부족의 403은 503으로 바뀌지 않는다', async () => {
      mode = 'deny'
      const response = await fetch(url)
      assert.equal(response.status, 403)
      assert.equal(await response.text(), 'permission-denied')
    })
    await t.test('앱이 직접 응답한 503 본문은 교체하지 않는다', async () => {
      mode = 'app-error'
      const response = await fetch(url)
      assert.equal(response.status, 503)
      assert.equal(await response.text(), 'application-maintenance')
    })
  } finally {
    if (created) command(docker, ['rm', '-f', name])
    server.closeAllConnections()
    await new Promise((resolve) => server.close(resolve))
    await unlink(configFile).catch((error) => { if (error.code !== 'ENOENT') throw error })
    await rmdir(directory)
  }
})
