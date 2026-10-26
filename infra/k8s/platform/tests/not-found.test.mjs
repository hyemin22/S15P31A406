import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { createHash, randomUUID } from 'node:crypto'
import { mkdtemp, mkdir, rm, writeFile } from 'node:fs/promises'
import http from 'node:http'
import os from 'node:os'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { setTimeout as delay } from 'node:timers/promises'
import test from 'node:test'

// 경로가 없는 앱 주소의 404 안내 화면(gateway.yaml의 not-found HTTPRoute → 정적 게이트웨이 8081)을 검증합니다.
// 렌더링한 로컬 오버레이의 Nginx 설정·화면·환경 값으로 정적 게이트웨이 컨테이너를 띄우고, 그 앞에 Envoy Gateway 1.9.2가
// HTTPRoute를 바꾼 것과 같은 모양(호스트를 적은 경로는 정확한 virtual host, 호스트 없는 경로는 '*')의 Envoy를 둡니다.
// 공유 Kubernetes 리소스는 바꾸지 않고, 만든 컨테이너·네트워크는 끝나면 지웁니다.
const root = fileURLToPath(new URL('../../../../', import.meta.url))
const kubectl = process.env.KUBECTL_BINARY || 'kubectl'
const docker = process.env.DOCKER_BINARY || 'docker'
// Envoy Gateway 1.9.2의 기본 프록시와 같은 버전, 정적 게이트웨이 Deployment와 같은 이미지입니다.
const envoyImage = 'envoyproxy/envoy:distroless-v1.39.1'
const nginxImage = 'nginxinc/nginx-unprivileged:1.30.6-alpine'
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

function request(port, host, pathname = '/', { method = 'GET', headers = {} } = {}) {
  return new Promise((resolve, reject) => {
    const outgoing = http.request(
      { host: '127.0.0.1', port, path: pathname, method, headers: { Host: host, ...headers } },
      (response) => {
        const chunks = []
        response.on('data', (chunk) => chunks.push(chunk))
        response.on('end', () =>
          resolve({ status: response.statusCode, headers: response.headers, body: Buffer.concat(chunks).toString('utf8') }),
        )
      },
    )
    outgoing.on('error', reject)
    outgoing.end()
  })
}

test('경로가 없는 앱 주소는 404 안내 화면, 배포된 앱 주소는 앱 응답을 그대로 준다', async (t) => {
  const rendered = command(kubectl, ['kustomize', path.join(root, 'infra/k8s/local')])
  const route = find(rendered, 'HTTPRoute', 'not-found')
  assert.ok(!/^\s+hostnames:/m.test(route), '호스트를 적지 않아야 모든 등록되지 않은 호스트를 받습니다')
  assert.match(route, /- name: static-gateway\n\s+port: 8081/)
  assert.match(route, /remove:\n\s+- Cookie\n\s+- Authorization/)
  assert.ok(!/SecurityPolicy|extAuth/.test(route))
  const env = find(rendered, 'ConfigMap', 'static-gateway-env')
  const homeUrl = scalar(env, 'GSCODE_HOME_URL')
  assert.equal(homeUrl, 'https://localhost:5173/')
  const template = block(find(rendered, 'ConfigMap', 'static-gateway-templates'), 'default.conf.template')
  const pagesMap = find(rendered, 'ConfigMap', 'static-gateway-pages')
  assert.match(pagesMap, /argocd.argoproj.io\/sync-options: ServerSideApply=true/)
  const page = block(pagesMap, 'not-found.html')
  const deployment = find(rendered, 'Deployment', 'static-gateway')
  assert.match(deployment, /mountPath: \/usr\/share\/nginx\/gscode/)
  assert.match(find(rendered, 'Service', 'static-gateway'), /name: not-found\n\s+port: 8081\n\s+targetPort: not-found/)
  assert.match(find(rendered, 'NetworkPolicy', 'static-gateway'), /- port: not-found/)

  let appRequests = 0
  const app = http.createServer((incoming, response) => {
    appRequests++
    response.statusCode = incoming.url === '/missing' ? 404 : 200
    response.end(incoming.url === '/missing' ? 'application-not-found' : 'application-ok')
  })
  await new Promise((resolve) => app.listen(0, '0.0.0.0', resolve))
  const id = randomUUID().slice(0, 8)
  const network = 'gscode-not-found-test-' + id
  const nginx = 'gscode-not-found-nginx-' + id
  const envoy = 'gscode-not-found-envoy-' + id
  const directory = await mkdtemp(path.join(os.tmpdir(), 'gscode-not-found-'))
  const created = []
  try {
    await mkdir(path.join(directory, 'templates'))
    await mkdir(path.join(directory, 'pages'))
    await mkdir(path.join(directory, 'envoy'))
    await writeFile(path.join(directory, 'templates/default.conf.template'), template)
    await writeFile(path.join(directory, 'pages/not-found.html'), page)
    // 정적 게이트웨이 Deployment와 같은 마운트 경로·환경 값입니다. 이름 풀이만 Docker 네트워크의 DNS를 씁니다.
    command(docker, ['network', 'create', network])
    created.push(['network', 'rm', network])
    command(docker, ['run', '-d', '--name', nginx, '--network', network, '-p', '127.0.0.1::8080',
      '-e', 'S3_ORIGIN=' + scalar(env, 'S3_ORIGIN'), '-e', 'S3_HOST=' + scalar(env, 'S3_HOST'),
      '-e', 'S3_PATH_PREFIX=' + scalar(env, 'S3_PATH_PREFIX'), '-e', 'RESOLVER=127.0.0.11',
      '-e', 'GSCODE_HOME_URL=' + homeUrl, '-e', 'APP_SHELL_ORIGIN=' + scalar(env, 'APP_SHELL_ORIGIN'),
      '--mount', 'type=bind,source=' + path.join(directory, 'templates') + ',target=/etc/nginx/templates,readonly',
      '--mount', 'type=bind,source=' + path.join(directory, 'pages') + ',target=/usr/share/nginx/gscode,readonly',
      nginxImage])
    created.unshift(['rm', '-f', nginx])

    // egctl x translate(1.9.2)로 확인한 변환 결과와 같은 route 설정입니다.
    const cluster = (name, address, port) => ({
      name, type: 'STRICT_DNS', connect_timeout: '1s',
      load_assignment: { cluster_name: name, endpoints: [{
        lb_endpoints: [{ endpoint: { address: { socket_address: { address, port_value: port } } } }],
      }] },
    })
    const removed = [...route.matchAll(/^\s+- (Cookie|Authorization)$/gm)].map((match) => match[1])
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
                { name: 'app', domains: ['fuel-price-dashboard.gscode.localhost'],
                  routes: [{ match: { prefix: '/' }, route: { cluster: 'app' } }] },
                { name: 'not-found', domains: ['*'],
                  routes: [{ match: { prefix: '/' }, request_headers_to_remove: removed, route: { cluster: 'not-found' } }] },
              ] },
              http_filters: [{
                name: 'envoy.filters.http.router',
                typed_config: { '@type': 'type.googleapis.com/envoy.extensions.filters.http.router.v3.Router' },
              }],
            },
          }] }],
        }],
        clusters: [cluster('app', 'host.docker.internal', app.address().port), cluster('not-found', nginx, 8081)],
      },
    }
    await writeFile(path.join(directory, 'envoy/envoy.json'), JSON.stringify(config))
    command(docker, ['run', '-d', '--name', envoy, '--network', network, '-p', '127.0.0.1::8080',
      '--mount', 'type=bind,source=' + path.join(directory, 'envoy') + ',target=/etc/envoy,readonly',
      envoyImage, '-c', '/etc/envoy/envoy.json', '--concurrency', '1', '--log-level', 'error'])
    created.unshift(['rm', '-f', envoy])
    const port = (name) => Number(command(docker, ['port', name, '8080/tcp']).trim().split(':').pop())
    const gateway = port(envoy)
    const staticGateway = port(nginx)
    let ready = false
    for (let attempt = 0; attempt < 100 && !ready; attempt++) {
      try {
        ready = (await request(gateway, 'nothing.gscode.localhost')).status === 404 &&
          (await request(staticGateway, 'static', '/healthz')).status === 200
      } catch {}
      if (!ready) await delay(100)
    }
    if (!ready) throw new Error('컨테이너 시작 실패: ' + command(docker, ['logs', nginx]) + command(docker, ['logs', envoy]))

    const expected = page.replaceAll('__GSCODE_HOME_URL__', homeUrl)
    for (const [host, pathname] of [
      ['nothing.gscode.localhost', '/'],
      ['fuel-price-dashboard.dev.gscode.localhost', '/'],
      ['not-deployed.gscode.localhost', '/reports/2026?tab=1'],
    ]) {
      await t.test(host + pathname + '는 404 안내 화면을 준다', async () => {
        const response = await request(gateway, host, pathname, { headers: { Cookie: 'session=synthetic' } })
        assert.equal(response.status, 404)
        assert.equal(response.headers['content-type'], 'text/html; charset=utf-8')
        assert.equal(response.headers['cache-control'], 'no-store')
        assert.equal(response.headers['referrer-policy'], 'no-referrer')
        assert.equal(response.headers['x-content-type-options'], 'nosniff')
        assert.ok(response.body === expected, '생성한 화면에 플랫폼 홈 주소만 넣어 응답해야 합니다')
        assert.ok(!response.body.includes('__GSCODE_'))
        assert.ok(response.body.includes('GSCode는 '), '플랫폼 소개가 필요합니다')
        assert.ok(response.body.includes('존재하지 않거나 아직 접속할 수 없는 페이지예요'))
        const links = [...response.body.matchAll(/<a [^>]*>/g)].map((match) => match[0])
        const back = links.find((link) => link.includes(' data-gscode-back'))
        assert.ok(back?.includes('href="' + homeUrl + '"'), '뒤로 가기는 스크립트가 없을 때 플랫폼 홈으로 가야 합니다')
        assert.ok(response.body.includes('이전 페이지로'))
        assert.ok(
          links.some((link) => link.includes('error-home-button') && link.includes('href="' + homeUrl + '"')),
          '플랫폼 홈 링크가 필요합니다',
        )
      })
    }
    await t.test('CSP는 스크립트를 뒤로 가기 스크립트의 해시로만 허용한다', async () => {
      const response = await request(gateway, 'nothing.gscode.localhost')
      const scripts = [...response.body.matchAll(/<script>([\s\S]*?)<\/script>/g)].map((match) => match[1])
      assert.equal(scripts.length, 1)
      assert.match(scripts[0], /history\.back\(\)/)
      const hash = createHash('sha256').update(scripts[0]).digest('base64')
      assert.equal(
        response.headers['content-security-policy'],
        "default-src 'none'; script-src 'sha256-" + hash + "'; style-src 'unsafe-inline'; font-src data:; img-src data:; base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
      )
      assert.ok(!/url\((?!['"]?data:)/i.test(response.body), '외부 파일을 읽지 않아야 합니다')
    })
    await t.test('HEAD·POST도 404로 끝난다', async () => {
      const head = await request(gateway, 'nothing.gscode.localhost', '/', { method: 'HEAD' })
      assert.equal(head.status, 404)
      assert.equal(head.body, '')
      const post = await request(gateway, 'nothing.gscode.localhost', '/api/items', { method: 'POST' })
      assert.equal(post.status, 404)
      assert.ok(post.body === expected, 'POST도 같은 안내 화면을 받아야 합니다')
    })
    await t.test('배포된 앱 주소는 모든 경로를 앱이 응답한다', async () => {
      const before = appRequests
      for (const pathname of ['/', '/not-found.html', '/reports/2026']) {
        const response = await request(gateway, 'fuel-price-dashboard.gscode.localhost', pathname)
        assert.equal(response.status, 200)
        assert.equal(response.body, 'application-ok')
      }
      const missing = await request(gateway, 'fuel-price-dashboard.gscode.localhost', '/missing')
      assert.equal(missing.status, 404)
      assert.equal(missing.body, 'application-not-found', '앱이 직접 준 404는 바꾸지 않습니다')
      assert.equal(appRequests, before + 4)
    })
    await t.test('정적 앱 포트(8080)의 기존 응답은 그대로다', async () => {
      assert.equal((await request(staticGateway, 'static', '/healthz')).body, 'ok\n')
      const missing = await request(staticGateway, 'static', '/')
      assert.equal(missing.status, 404)
      assert.equal(missing.body, 'Not Found\n')
    })
  } finally {
    for (const args of created) {
      try { command(docker, args) } catch {}
    }
    app.closeAllConnections()
    await new Promise((resolve) => app.close(resolve))
    await rm(directory, { recursive: true, force: true })
  }
})
