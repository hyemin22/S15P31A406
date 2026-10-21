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
  execFileSync(binary, args, { encoding: 'utf8', maxBuffer: 8 * 1024 * 1024, windowsHide: true })
const render = (origin) =>
  command(helm, ['template', 'verification', chart, '--set', 'domain=sales', '--set', 'backend.name=app',
    '--set-string', 'platformOrigin=' + origin])
const document = (yaml, kind) => {
  const result = yaml.split(/^---\s*$/m).find((part) => part.includes('\nkind: ' + kind + '\n'))
  assert.ok(result, kind + ' 리소스가 필요합니다')
  return result
}
const setting = (yaml, name) => {
  const match = yaml.match(new RegExp('^\\s*(?:- )?' + name + ': (.+)$', 'm'))
  assert.ok(match, name + ' 설정이 필요합니다')
  return match[1]
}
// 정해진 차트 출력에서 필요한 값만 읽습니다. 임의 YAML 파서를 구현하지 않습니다.
function configuration(yaml, port) {
  const security = document(yaml, 'SecurityPolicy')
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
  const headers = [...policy.matchAll(/- name: ([A-Za-z-]+)\r?\n\s+value: (.+)/g)]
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
              ...headers,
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
  const server = http.createServer((request, response) => {
    if (request.url.startsWith('/internal/v1/app-access/check')) {
      if (mode === 'disconnect') return request.socket.destroy()
      response.statusCode = mode === 'deny' ? 403 : mode === 'auth-error' ? 503 : 200
      response.end(mode === 'deny' ? 'permission-denied' : 'auth-response')
    } else {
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
