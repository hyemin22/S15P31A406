import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { createHash, randomUUID } from 'node:crypto'
import { copyFile, mkdtemp, mkdir, readFile, rm, writeFile } from 'node:fs/promises'
import http from 'node:http'
import os from 'node:os'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { setTimeout as delay } from 'node:timers/promises'
import test from 'node:test'

// 앱 주소의 플랫폼 머리말(ADR 0024)을 검증합니다. 같은 앱 주소에서 브라우저의 문서 이동만 머리말(정적 게이트웨이 8082)로 가고,
// iframe 문서·정적 파일·API·헤더 없는 호출은 앱으로 가는지 봅니다. 공통 파비콘 세 경로는 외부 인증 없이 정적 게이트웨이가 응답합니다(S15P31A406-378).
// 앱 경로 차트(infra/helm/app-access)를 렌더링한 규칙을 Envoy Gateway 1.9.2가 바꾸는 모양(경로 길이 → 메서드·헤더 조건 수 순서)의
// Envoy로 옮기고, 렌더링한 로컬 오버레이의 Nginx 설정으로 정적 게이트웨이를 띄웁니다. 배포 포털과 앱은 이 테스트의 HTTP 서버입니다.
// 공유 Kubernetes 리소스는 바꾸지 않고, 만든 컨테이너·네트워크는 끝나면 지웁니다.
const root = fileURLToPath(new URL('../../../../', import.meta.url))
const kubectl = process.env.KUBECTL_BINARY || 'kubectl'
const helm = process.env.HELM_BINARY || 'helm'
const docker = process.env.DOCKER_BINARY || 'docker'
const envoyImage = 'envoyproxy/envoy:distroless-v1.39.1'
const nginxImage = 'public.ecr.aws/nginx/nginx-unprivileged:1.30.7-alpine'
const host = 'fuel-price-dashboard.dev.gscode.localhost'
const publicHost = 'fuel-price-dashboard.gscode.localhost'
const command = (binary, args) =>
  execFileSync(binary, args, { encoding: 'utf8', maxBuffer: 32 * 1024 * 1024, windowsHide: true })

const documents = (yaml) => yaml.split(/^---\s*$/m)
const find = (yaml, kind, name) => {
  const result = documents(yaml).find(
    (part) => part.includes('\nkind: ' + kind + '\n') && new RegExp('^  name: ' + name, 'm').test(part),
  )
  assert.ok(result, kind + ' ' + name + ' 리소스가 필요합니다')
  return result
}
// kustomize가 쓰는 ConfigMap data의 블록 문자열(key: |)만 읽습니다. 임의 YAML 파서를 구현하지 않습니다.
const block = (document, key) => {
  const lines = document.split('\n')
  const start = lines.findIndex((line) => line === '  ' + key + ': |' || line === '  ' + key + ': |-')
  assert.ok(start >= 0, key + ' 값이 필요합니다')
  const body = []
  for (const line of lines.slice(start + 1)) {
    if (line !== '' && !line.startsWith('    ')) break
    body.push(line.slice(4))
  }
  while (body.at(-1) === '') body.pop()
  return body.join('\n') + (lines[start].endsWith('|') ? '\n' : '')
}
const scalar = (document, key) => {
  const match = document.match(new RegExp('^  ' + key + ': (.+)$', 'm'))
  assert.ok(match, key + ' 값이 필요합니다')
  return match[1].replace(/^'(.*)'$/, '$1')
}
// 차트의 흐름 형식 한 줄({ name: X, value: Y })만 읽습니다.
const pairs = (text) =>
  [...text.matchAll(/\{ name: ([A-Za-z-]+), value: ("[^"]*"|[^ }]+) \}/g)].map(([, name, value]) => ({
    name,
    value: value.startsWith('"') ? JSON.parse(value) : value,
  }))

function request(port, pathname = '/', { method = 'GET', headers = {} } = {}) {
  return new Promise((resolve, reject) => {
    const outgoing = http.request(
      { host: '127.0.0.1', port, path: pathname, method, headers: { Host: host, ...headers } },
      (response) => {
        const chunks = []
        response.on('data', (chunk) => chunks.push(chunk))
        response.on('end', () =>
          resolve({
            status: response.statusCode,
            headers: response.headers,
            raw: response.rawHeaders,
            bytes: Buffer.concat(chunks),
            body: Buffer.concat(chunks).toString('utf8'),
          }),
        )
      },
    )
    outgoing.on('error', reject)
    outgoing.end()
  })
}
// 같은 이름으로 여러 번 온 응답 헤더를 따로 읽습니다(Node는 합쳐서 보여 줌).
const all = (response, name) =>
  response.raw.flatMap((value, index) => (index % 2 === 0 && value.toLowerCase() === name ? [response.raw[index + 1]] : []))
const navigation = { 'Sec-Fetch-Dest': 'document', 'Sec-Fetch-Mode': 'navigate', 'Sec-Fetch-Site': 'none' }

// 운영 정적 게이트웨이는 머리말 파일을 플랫폼 앱 Namespace의 배포 포털 Service에서 읽습니다(S15P31A406-286).
// Namespace는 eks/bootstrap.sh가 등록하는 Argo CD Application(gscode-platform-apps)의 destination에서 읽습니다.
test('운영 오버레이의 APP_SHELL_ORIGIN은 플랫폼 앱 Namespace의 배포 포털 Service를 가리킨다', async () => {
  const bootstrap = (await readFile(path.join(root, 'infra/k8s/eks/bootstrap.sh'), 'utf8')).replaceAll('\r\n', '\n')
  const application = bootstrap.split(/^kind: Application$/m).find((part) => /^  name: gscode-platform-apps$/m.test(part))
  assert.ok(application, 'gscode-platform-apps Application이 필요합니다')
  const namespace = application.match(/^  destination:\n(?:    .+\n)*?    namespace: (\S+)$/m)?.[1]
  assert.equal(namespace, 'gscode')
  const platformApps = command(helm, ['template', 'platform', path.join(root, 'infra/helm/platform-apps'), '--namespace', namespace,
    '--set', 'global.imageRegistry=registry.example.invalid', '--set', 'global.db.host=db.example.invalid',
    ...['auth', 'deploymentBackend', 'deploymentFrontend', 'opsBackend', 'opsFrontend'].flatMap((name) => ['--set', 'images.' + name + '.tag=test'])])
  const port = find(platformApps, 'Service', 'deployment-frontend$').match(/ports: \[\{name: http, port: (\d+),/)?.[1]
  assert.ok(port, '배포 포털 Service의 http 포트가 필요합니다')
  const env = find(command(kubectl, ['kustomize', path.join(root, 'infra/k8s/eks')]), 'ConfigMap', 'static-gateway-env')
  assert.equal(scalar(env, 'APP_SHELL_ORIGIN'), 'http://deployment-frontend.' + namespace + '.svc.cluster.local:' + port)
})

test('앱 주소의 문서 이동은 머리말, 그 밖의 요청은 앱이 응답한다', async (t) => {
  const rendered = command(kubectl, ['kustomize', path.join(root, 'infra/k8s/local')])
  const env = find(rendered, 'ConfigMap', 'static-gateway-env')
  assert.equal(scalar(env, 'APP_SHELL_ORIGIN'), 'http://host.docker.internal:5176')
  const template = block(find(rendered, 'ConfigMap', 'static-gateway-templates'), 'default.conf.template')
  assert.match(find(rendered, 'Service', 'static-gateway'), /name: app-shell\n\s+port: 8082\n\s+targetPort: app-shell/)
  assert.match(find(rendered, 'Deployment', 'static-gateway'), /containerPort: 8082\n\s+name: app-shell/)
  assert.match(find(rendered, 'NetworkPolicy', 'static-gateway'), /- port: app-shell/)
  const icons = ['favicon.ico', 'favicon.svg', 'apple-touch-icon.png']
  const iconMap = find(rendered, 'ConfigMap', 'static-gateway-icons')
  for (const name of icons) assert.match(iconMap, new RegExp('^  ' + name.replaceAll('.', '\\.') + ': ', 'm'), name)
  assert.match(find(rendered, 'Deployment', 'static-gateway'), /mountPath: \/usr\/share\/nginx\/gscode-icons\n\s+name: icons/)

  const chart = command(helm, ['template', 'fuel', path.join(root, 'infra/helm/app-access'), '--set', 'domain=fuel-price-dashboard',
    '--set', 'backend.name=app', '--set', 'baseDomain=gscode.localhost'])
  const content = find(chart, 'HTTPRoute', 'fuel-content')
  assert.match(content, new RegExp('hostnames: \\["' + host.replaceAll('.', '\\.') + '"\\]'))
  const [shellRule, documentRule, appRule] = content.split(/^    - matches:$/m).slice(1)
  assert.ok(shellRule && documentRule && appRule, '머리말 규칙, 앱 문서 규칙, 앱 규칙이 필요합니다')
  const shellHeaders = pairs(shellRule.split('filters:')[0])
  assert.deepEqual(shellHeaders, [
    { name: 'Sec-Fetch-Dest', value: 'document' },
    { name: 'Sec-Fetch-Mode', value: 'navigate' },
  ])
  assert.match(shellRule, /method: GET/)
  assert.match(shellRule, /path: \{ type: PathPrefix, value: \/_gscode\/shell\/ \}/)
  const removed = shellRule.match(/remove: \[([^\]]+)\]/)[1].split(',').map((value) => value.trim())
  assert.deepEqual(removed, ['Cookie', 'Authorization', 'X-GSCode-Member-Id'])
  assert.match(shellRule, /- name: static-gateway\n\s+namespace: gscode-gateway\n\s+port: 8082/)
  const responseRemoved = appRule.match(/remove: \[([^\]]+)\]/)[1].split(',').map((value) => value.trim())
  const responseAdd = pairs(appRule.split('add:')[1])
  assert.deepEqual(responseRemoved, ['X-Frame-Options'])
  assert.deepEqual(responseAdd, [
    { name: 'Content-Security-Policy', value: "frame-ancestors 'self' https://gscode.localhost" },
    { name: 'Vary', value: 'Sec-Fetch-Dest' },
  ])
  // 앱 문서 규칙(S15P31A406-424): iframe·문서 요청만 받아 앱 규칙과 같은 헤더에 더해 Cache-Control을 no-store로 덮어씁니다.
  const documentDests = documentRule.split('filters:')[0].split(/^        - path:/m).slice(1).map(pairs)
  assert.deepEqual(documentDests, [[{ name: 'Sec-Fetch-Dest', value: 'iframe' }], [{ name: 'Sec-Fetch-Dest', value: 'document' }]])
  assert.ok(!/method:/.test(documentRule))
  const documentSet = pairs(documentRule.split('set:')[1].split('add:')[0])
  assert.deepEqual(documentSet, [{ name: 'Cache-Control', value: 'no-store' }])
  assert.deepEqual(documentRule.match(/remove: \[([^\]]+)\]/)[1].split(',').map((value) => value.trim()), responseRemoved)
  assert.deepEqual(pairs(documentRule.split('add:')[1]), responseAdd)
  assert.equal(documentRule.split('backendRefs:')[1].trim(), appRule.split('backendRefs:')[1].split('---')[0].trim())
  // 머리말 규칙도 같은 HTTPRoute라 외부 인증 정책이 함께 붙습니다.
  assert.match(find(chart, 'SecurityPolicy', 'fuel-authorization'), /name: fuel-content/)
  // 공통 파비콘은 content와 다른 HTTPRoute라 외부 인증이 붙지 않고, 쿠키·인증 헤더 없이 머리말 포트로 갑니다.
  const iconRoute = find(chart, 'HTTPRoute', 'fuel-icons')
  assert.match(iconRoute, new RegExp('hostnames: \\["' + host.replaceAll('.', '\\.') + '"\\]'))
  assert.deepEqual([...iconRoute.matchAll(/path: \{ type: Exact, value: \/([^ ]+) \}/g)].map((match) => match[1]), icons)
  assert.ok(!/PathPrefix|method:|headers:/.test(iconRoute), '정확한 세 경로만 받습니다')
  const iconRemoved = iconRoute.match(/remove: \[([^\]]+)\]/)[1].split(',').map((value) => value.trim())
  assert.deepEqual(iconRemoved, ['Cookie', 'Authorization', 'X-GSCode-Member-Id'])
  assert.match(iconRoute, /- name: static-gateway\n\s+namespace: gscode-gateway\n\s+port: 8082/)
  assert.ok(!/name: fuel-icons/.test(find(chart, 'SecurityPolicy', 'fuel-authorization')))
  const login = find(chart, 'HTTPRoute', 'fuel-login')
  assert.match(login, /value: \/_gscode\/auth\/session \}\n\s+method: GET/)
  assert.match(login, /value: \/_gscode\/auth\/logout \}\n\s+method: POST/)

  // 배포 포털(머리말 파일)과 앱을 대신하는 서버입니다.
  const portalRequests = []
  const portal = http.createServer((incoming, response) => {
    portalRequests.push({ url: incoming.url, headers: incoming.headers })
    // 실제 배포 포털 Nginx처럼 모든 응답에 보안 헤더를 붙입니다(S15P31A406-575). 앱 주소에는 정적 게이트웨이 값만 가야 합니다.
    response.setHeader('Strict-Transport-Security', 'max-age=31536000')
    response.setHeader('X-Content-Type-Options', 'nosniff')
    response.setHeader('Referrer-Policy', 'strict-origin-when-cross-origin')
    if (incoming.url === '/_gscode/shell/' || incoming.url === '/_gscode/shell/index.html') {
      response.setHeader('Content-Type', 'text/html')
      response.setHeader('Cache-Control', 'no-cache')
      response.setHeader('Set-Cookie', 'portal=leak')
      return response.end('<!doctype html><title>GSCode</title><script type="module" src="/_gscode/shell/assets/app.js"></script>')
    }
    if (incoming.url.startsWith('/_gscode/shell/assets/app.js')) {
      response.setHeader('Content-Type', 'text/javascript')
      return response.end('console.log("shell")')
    }
    response.statusCode = 404
    response.end('portal-not-found')
  })
  const appRequests = []
  const app = http.createServer((incoming, response) => {
    appRequests.push({ url: incoming.url, method: incoming.method, headers: incoming.headers })
    // 템플릿 앱(Spring Boot 정적 파일)처럼 Cache-Control 없이 Last-Modified만 줍니다. 브라우저가 휴리스틱으로 캐시할 수 있는 응답입니다.
    response.setHeader('Last-Modified', 'Mon, 02 Nov 2026 08:00:00 GMT')
    response.setHeader('X-Frame-Options', 'DENY')
    response.setHeader('Content-Security-Policy', "default-src 'self'")
    response.end('application:' + incoming.method + ' ' + incoming.url)
  })
  await new Promise((resolve) => portal.listen(0, '0.0.0.0', resolve))
  await new Promise((resolve) => app.listen(0, '0.0.0.0', resolve))
  const id = randomUUID().slice(0, 8)
  const network = 'gscode-app-shell-test-' + id
  const nginx = 'gscode-app-shell-nginx-' + id
  const envoy = 'gscode-app-shell-envoy-' + id
  const directory = await mkdtemp(path.join(os.tmpdir(), 'gscode-app-shell-'))
  const created = []
  try {
    await mkdir(path.join(directory, 'templates'))
    await mkdir(path.join(directory, 'envoy'))
    await mkdir(path.join(directory, 'icons'))
    await writeFile(path.join(directory, 'templates/default.conf.template'), template)
    for (const name of icons) {
      await copyFile(path.join(root, 'infra/k8s/platform/static-gateway/icons', name), path.join(directory, 'icons', name))
    }
    command(docker, ['network', 'create', network])
    created.push(['network', 'rm', network])
    command(docker, ['run', '-d', '--name', nginx, '--network', network, '-p', '127.0.0.1::8080',
      '-e', 'S3_ORIGIN=' + scalar(env, 'S3_ORIGIN'), '-e', 'S3_HOST=' + scalar(env, 'S3_HOST'),
      '-e', 'S3_PATH_PREFIX=' + scalar(env, 'S3_PATH_PREFIX'), '-e', 'RESOLVER=127.0.0.11',
      '-e', 'GSCODE_HOME_URL=' + scalar(env, 'GSCODE_HOME_URL'),
      '-e', 'APP_SHELL_ORIGIN=http://host.docker.internal:' + portal.address().port,
      '--mount', 'type=bind,source=' + path.join(directory, 'templates') + ',target=/etc/nginx/templates,readonly',
      '--mount', 'type=bind,source=' + path.join(directory, 'icons') + ',target=/usr/share/nginx/gscode-icons,readonly',
      nginxImage])
    created.unshift(['rm', '-f', nginx])

    const cluster = (name, address, port) => ({
      name, type: 'STRICT_DNS', connect_timeout: '1s',
      load_assignment: { cluster_name: name, endpoints: [{
        lb_endpoints: [{ endpoint: { address: { socket_address: { address, port_value: port } } } }],
      }] },
    })
    const exact = (name, value) => ({ name: name.toLowerCase(), string_match: { exact: value } })
    const toShell = { cluster: 'shell' }
    const shellRoute = (match) => ({ match, request_headers_to_remove: removed, route: toShell })
    // Envoy Gateway가 정렬하는 순서: 정확한 경로 → 긴 경로 → 메서드·헤더 조건이 많은 규칙 → 나머지
    const routes = [
      ...icons.map((name) => ({ match: { path: '/' + name }, request_headers_to_remove: iconRemoved, route: toShell })),
      shellRoute({ prefix: '/_gscode/shell/' }),
      shellRoute({ prefix: '/', headers: [exact(':method', 'GET'), ...shellHeaders.map(({ name, value }) => exact(name, value))] }),
      ...documentDests.map((headers) => ({
        match: { prefix: '/', headers: headers.map(({ name, value }) => exact(name, value)) },
        response_headers_to_remove: responseRemoved,
        response_headers_to_add: [
          ...documentSet.map(({ name, value }) => ({ header: { key: name, value }, append_action: 'OVERWRITE_IF_EXISTS_OR_ADD' })),
          ...responseAdd.map(({ name, value }) => ({ header: { key: name, value }, append_action: 'APPEND_IF_EXISTS_OR_ADD' })),
        ],
        route: { cluster: 'app' },
      })),
      {
        match: { prefix: '/' },
        response_headers_to_remove: responseRemoved,
        response_headers_to_add: [
          ...responseAdd.map(({ name, value }) => ({ header: { key: name, value }, append_action: 'APPEND_IF_EXISTS_OR_ADD' })),
        ],
        route: { cluster: 'app' },
      },
    ]
    const config = {
      static_resources: {
        listeners: [{
          name: 'http', address: { socket_address: { address: '0.0.0.0', port_value: 8080 } },
          filter_chains: [{ filters: [{
            name: 'envoy.filters.network.http_connection_manager',
            typed_config: {
              '@type': 'type.googleapis.com/envoy.extensions.filters.network.http_connection_manager.v3.HttpConnectionManager',
              stat_prefix: 'test', codec_type: 'AUTO',
              route_config: { name: 'gscode-gateway/gscode/http', ignore_port_in_host_matching: true, virtual_hosts: [
                { name: 'app', domains: [host, publicHost], routes },
              ] },
              http_filters: [{
                name: 'envoy.filters.http.router',
                typed_config: { '@type': 'type.googleapis.com/envoy.extensions.filters.http.router.v3.Router' },
              }],
            },
          }] }],
        }],
        clusters: [cluster('app', 'host.docker.internal', app.address().port), cluster('shell', nginx, 8082)],
      },
    }
    await writeFile(path.join(directory, 'envoy/envoy.json'), JSON.stringify(config))
    command(docker, ['run', '-d', '--name', envoy, '--network', network, '-p', '127.0.0.1::8080',
      '--mount', 'type=bind,source=' + path.join(directory, 'envoy') + ',target=/etc/envoy,readonly',
      envoyImage, '-c', '/etc/envoy/envoy.json', '--concurrency', '1', '--log-level', 'error'])
    created.unshift(['rm', '-f', envoy])
    const port = (name) => Number(command(docker, ['port', name, '8080/tcp']).trim().split(':').pop())
    const gateway = port(envoy)
    let ready = false
    for (let attempt = 0; attempt < 100 && !ready; attempt++) {
      try {
        ready = (await request(gateway, '/', { headers: navigation })).body.includes('<title>GSCode</title>')
      } catch {}
      if (!ready) await delay(100)
    }
    if (!ready) throw new Error('컨테이너 시작 실패: ' + command(docker, ['logs', nginx]) + command(docker, ['logs', envoy]))

    const shellHeadersOf = (response) => {
      assert.equal(response.headers['cache-control'], 'no-store')
      assert.equal(response.headers.vary, 'Sec-Fetch-Dest, Sec-Fetch-Mode')
      assert.equal(response.headers['x-frame-options'], 'DENY')
      assert.equal(response.headers['x-content-type-options'], 'nosniff')
      assert.equal(response.headers['referrer-policy'], 'same-origin')
      assert.equal(response.headers['strict-transport-security'], undefined, '배포 포털의 보안 헤더는 앱 주소로 넘기지 않습니다')
      assert.equal(response.headers['set-cookie'], undefined, '배포 포털의 쿠키를 앱 주소에 두지 않습니다')
      const policy = response.headers['content-security-policy']
      assert.match(policy, /frame-ancestors 'none'/)
      // 머리말은 탭 아이콘을 data: 주소로 담습니다. 아이콘 요청이 앱 주소의 외부 인증에 막히지 않게 따로 요청하지 않습니다.
      assert.match(policy, /img-src 'self' data:/)
      assert.match(policy, new RegExp("script-src " + host.replaceAll('.', '\\.') + "/_gscode/shell/ 'sha256-"))
      return policy
    }

    await t.test('주소창 이동·새로고침(어느 경로든)은 머리말 문서를 받고, 쿠키는 배포 포털로 넘기지 않는다', async () => {
      for (const pathname of ['/', '/reports/2026?tab=1', '/assets/index.js']) {
        portalRequests.length = 0
        const response = await request(gateway, pathname, {
          headers: { ...navigation, Cookie: '__Host-gscode_browser=synthetic; preference=dark', Authorization: 'Bearer synthetic' },
        })
        assert.equal(response.status, 200)
        assert.match(response.body, /<title>GSCode<\/title>/)
        shellHeadersOf(response)
        assert.equal(portalRequests.length, 1)
        assert.equal(portalRequests[0].url, '/_gscode/shell/')
        assert.equal(portalRequests[0].headers.cookie, undefined)
        assert.equal(portalRequests[0].headers.authorization, undefined)
      }
    })

    await t.test('머리말 파일(/_gscode/shell/)은 경로·쿼리 그대로 배포 포털에서 받는다', async () => {
      portalRequests.length = 0
      const response = await request(gateway, '/_gscode/shell/assets/app.js?v=1', {
        headers: { 'Sec-Fetch-Dest': 'script', Cookie: 'preference=dark' },
      })
      assert.equal(response.status, 200)
      assert.equal(response.body, 'console.log("shell")')
      assert.equal(response.headers['x-content-type-options'], 'nosniff')
      assert.equal(response.headers['referrer-policy'], undefined)
      assert.equal(response.headers['strict-transport-security'], undefined)
      assert.equal(portalRequests[0].url, '/_gscode/shell/assets/app.js?v=1')
      assert.equal(portalRequests[0].headers.cookie, undefined)
      // 머리말 JS·CSS(해시 이름)는 브라우저에 오래 캐시하고(S15P31A406-595), 그 밖의 머리말 파일은 매번 확인합니다. 배포 포털의 값은 버립니다.
      assert.deepEqual(all(response, 'cache-control'), ['public, max-age=31536000, immutable'])
      const shellIndex = await request(gateway, '/_gscode/shell/index.html', { headers: { 'Sec-Fetch-Dest': 'empty' } })
      assert.equal(shellIndex.status, 200)
      assert.deepEqual(all(shellIndex, 'cache-control'), ['no-cache'])
      assert.equal(shellIndex.headers['set-cookie'], undefined)
      // 없는 머리말 파일(404)에는 오래 캐시하는 헤더를 붙이지 않습니다.
      const missing = await request(gateway, '/_gscode/shell/assets/missing.js', { headers: { 'Sec-Fetch-Dest': 'script' } })
      assert.equal(missing.status, 404)
      assert.deepEqual(all(missing, 'cache-control'), [])
      // 경로를 그대로 넘기므로 배포 포털의 다른 경로로 나갈 수 있는 모양은 막습니다(Nginx가 정리한 경로는 머리말 문서가 됨).
      portalRequests.length = 0
      for (const pathname of ['/_gscode/shell/..%2f..%2fetc', '/_gscode/shell/%2e%2e/x', '/_gscode/shell/assets//app.js']) {
        const response = await request(gateway, pathname)
        assert.notEqual(response.body, 'portal-not-found', pathname)
      }
      assert.equal((await request(gateway, '/_gscode/shell/assets//app.js')).status, 404)
      assert.ok(
        portalRequests.every(({ url }) => url === '/_gscode/shell/'),
        '배포 포털에는 머리말 문서 경로만 가야 합니다: ' + portalRequests.map(({ url }) => url).join(', '),
      )
      assert.equal((await request(gateway, '/_gscode/shell/assets/app.js', { method: 'POST' })).status, 405)
    })

    await t.test('iframe 문서·정적 파일·API·헤더 없는 호출·POST 이동은 앱이 응답하고, 같은 출처와 포털 프레임만 허용한다', async () => {
      // 마지막 값은 앱 문서라 브라우저에 저장하지 않는지(Cache-Control: no-store, S15P31A406-424)입니다.
      const cases = [
        ['GET', '/reports/2026?tab=1', { 'Sec-Fetch-Dest': 'iframe', 'Sec-Fetch-Mode': 'navigate' }, true],
        ['GET', '/assets/index.js', { 'Sec-Fetch-Dest': 'script', 'Sec-Fetch-Mode': 'cors' }, false],
        ['GET', '/api/items', { 'Sec-Fetch-Dest': 'empty', 'Sec-Fetch-Mode': 'cors' }, false],
        ['GET', '/actuator/health', { Authorization: 'Bearer synthetic' }, false],
        ['GET', '/', {}, false],
        ['GET', '/', { 'Sec-Fetch-Dest': 'document' }, true],
        ['POST', '/form', navigation, true],
        ['HEAD', '/', navigation, true],
      ]
      for (const [method, pathname, headers, document] of cases) {
        const before = appRequests.length
        const response = await request(gateway, pathname, { method, headers })
        assert.equal(response.status, 200, method + ' ' + pathname)
        if (method !== 'HEAD') assert.equal(response.body, 'application:' + method + ' ' + pathname)
        assert.equal(appRequests.length, before + 1)
        assert.deepEqual(all(response, 'x-frame-options'), [], '앱의 DENY를 지우고 CSP frame-ancestors로 정합니다')
        assert.deepEqual(all(response, 'content-security-policy'), ["default-src 'self'", "frame-ancestors 'self' https://gscode.localhost"])
        assert.deepEqual(all(response, 'vary'), ['Sec-Fetch-Dest'])
        // 공개 범위가 바뀐 뒤 브라우저가 저장해 둔 앱 문서로 외부 인증을 건너뛰지 않게 합니다. 정적 파일·API는 앱의 캐시 설정을 그대로 둡니다.
        assert.deepEqual(all(response, 'cache-control'), document ? ['no-store'] : [], method + ' ' + pathname)
        assert.equal(response.headers['last-modified'], 'Mon, 02 Nov 2026 08:00:00 GMT')
      }
    })

    await t.test('공통 파비콘 세 경로는 앱·배포 포털로 가지 않고 플랫폼 아이콘 파일을 준다', async () => {
      const types = { 'favicon.ico': 'image/x-icon', 'favicon.svg': 'image/svg+xml', 'apple-touch-icon.png': 'image/png' }
      for (const name of icons) {
        const appBefore = appRequests.length
        portalRequests.length = 0
        // 앱 문서에서 오는 아이콘 요청과, 주소창으로 직접 연 경우(문서 이동)도 같습니다.
        for (const headers of [{ 'Sec-Fetch-Dest': 'image', Cookie: 'session=synthetic' }, navigation]) {
          const response = await request(gateway, '/' + name, { headers })
          assert.equal(response.status, 200, name)
          assert.ok(response.bytes.equals(await readFile(path.join(directory, 'icons', name))), name + ' 파일 그대로여야 합니다')
          assert.equal(response.headers['content-type'], types[name])
          assert.equal(response.headers['cache-control'], 'public, max-age=86400')
          assert.equal(response.headers['x-content-type-options'], 'nosniff')
          assert.match(response.headers['content-security-policy'], /^default-src 'none'; img-src data:;/)
        }
        assert.equal(appRequests.length, appBefore, '앱으로 보내지 않습니다')
        assert.equal(portalRequests.length, 0, '배포 포털로 보내지 않습니다')
      }
      assert.equal((await request(gateway, '/favicon.ico', { method: 'POST' })).status, 405)
      // 다른 아이콘 경로는 그대로 앱이 응답합니다.
      const other = await request(gateway, '/icons/favicon.ico')
      assert.equal(other.body, 'application:GET /icons/favicon.ico')
    })

    await t.test('배포 포털에 닿지 않으면 머리말 없이 같은 경로의 앱을 띄우는 화면으로 대신한다', async () => {
      portal.closeAllConnections()
      await new Promise((resolve) => portal.close(resolve))
      const response = await request(gateway, '/reports/2026?tab=1', { headers: navigation })
      assert.equal(response.status, 200)
      const policy = shellHeadersOf(response)
      const scripts = [...response.body.matchAll(/<script>([\s\S]*?)<\/script>/g)].map((match) => match[1])
      assert.equal(scripts.length, 1)
      assert.match(scripts[0], /location\.origin/)
      assert.match(scripts[0], /top===self/)
      const hash = createHash('sha256').update(scripts[0]).digest('base64')
      assert.ok(policy.includes("'sha256-" + hash + "'"), 'CSP가 대체 화면의 스크립트 해시를 허용해야 합니다')
      assert.match(response.body, /<iframe id="f" title="앱 화면"><\/iframe>/)
      // 확인용 주소면 머리말처럼 탭 제목에 (Preview)를 붙이고, 공개 주소는 붙이지 않습니다.
      assert.match(response.body, /<title>GSCode \(Preview\) \| GS칼텍스<\/title>/)
      const publicResponse = await request(gateway, '/reports/2026', { headers: { ...navigation, Host: publicHost } })
      assert.equal(publicResponse.status, 200)
      assert.match(publicResponse.body, /<title>GSCode \| GS칼텍스<\/title>/)
    })
  } finally {
    for (const args of created) {
      try { command(docker, args) } catch {}
    }
    for (const server of [portal, app]) {
      server.closeAllConnections()
      if (server.listening) await new Promise((resolve) => server.close(resolve))
    }
    await rm(directory, { recursive: true, force: true })
  }
})
