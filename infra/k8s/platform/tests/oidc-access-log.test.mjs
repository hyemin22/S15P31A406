import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { randomUUID } from 'node:crypto'
import { mkdtemp, writeFile, rm } from 'node:fs/promises'
import http from 'node:http'
import os from 'node:os'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { setTimeout as delay } from 'node:timers/promises'
import test from 'node:test'

const root = fileURLToPath(new URL('../../../../', import.meta.url))
const command = (binary, args) => execFileSync(binary, args, {
  encoding: 'utf8', windowsHide: true, maxBuffer: 8 * 1024 * 1024,
})
const kubectl = process.env.KUBECTL_BINARY || 'kubectl'
const docker = process.env.DOCKER_BINARY || 'docker'

function formatFor(environment) {
  const yaml = command(kubectl, ['kustomize', path.join(root, 'infra/k8s', environment)])
  const documents = yaml.replaceAll('\r\n', '\n').split(/^---\s*$/m)
  const proxy = documents.find((doc) => /\nkind: EnvoyProxy\n/.test(doc))
  const gateway = documents.find((doc) => /\nkind: Gateway\n/.test(doc))
  assert.ok(proxy && gateway)
  assert.match(gateway, /parametersRef:\s+group: gateway.envoyproxy.io\s+kind: EnvoyProxy\s+name: gscode/)
  assert.match(proxy, /path: \/dev\/stdout/)
  assert.match(proxy, /type: JSON/)
  const format = Object.fromEntries([...proxy.matchAll(/^\s+([a-z_]+): ['"](%[^'"\r\n]+%)['"]$/gm)]
    .map((match) => [match[1], match[2]]))
  assert.equal(format.response_code, '%RESPONSE_CODE%')
  assert.equal(format.route, '%ROUTE_NAME%')
  assert.doesNotMatch(JSON.stringify(format), /:PATH|ORIGINAL-PATH|REFERER|COOKIE|AUTHORIZATION|LOCATION/i)
  if (environment === 'eks') assert.match(yaml, /access_logs.s3.enabled=false/)
  return format
}

test('로컬·운영 렌더링의 로그가 인증 쿼리와 민감 헤더를 제외하고 요청 결과를 유지한다', async () => {
  const format = formatFor('local')
  assert.deepEqual(format, formatFor('eks'))
  const directory = await mkdtemp(path.join(os.tmpdir(), 'gscode-oidc-log-'))
  const name = 'gscode-oidc-log-' + randomUUID()
  const configuration = {
    static_resources: { listeners: [{
      name: 'test', address: { socket_address: { address: '0.0.0.0', port_value: 8080 } },
      filter_chains: [{ filters: [{ name: 'envoy.filters.network.http_connection_manager', typed_config: {
        '@type': 'type.googleapis.com/envoy.extensions.filters.network.http_connection_manager.v3.HttpConnectionManager',
        stat_prefix: 'test',
        route_config: { name: 'test', virtual_hosts: [{ name: 'test', domains: ['*'], routes: [{
          name: 'oidc-callback', match: { prefix: '/' }, direct_response: { status: 200 },
        }] }] },
        http_filters: [{ name: 'envoy.filters.http.router', typed_config: {
          '@type': 'type.googleapis.com/envoy.extensions.filters.http.router.v3.Router',
        } }],
        access_log: [{ name: 'envoy.access_loggers.file', typed_config: {
          '@type': 'type.googleapis.com/envoy.extensions.access_loggers.file.v3.FileAccessLog',
          path: '/dev/stdout', log_format: { json_format: format },
        } }],
      } }] }],
    }] },
  }
  const configPath = path.join(directory, 'envoy.json')
  await writeFile(configPath, JSON.stringify(configuration))
  let started = false
  try {
    command(docker, ['run', '--rm', '-d', '--name', name, '-p', '127.0.0.1::8080',
      '--mount', `type=bind,src=${configPath},dst=/etc/envoy/envoy.json,readonly`,
      'envoyproxy/envoy:distroless-v1.39.1', '-c', '/etc/envoy/envoy.json', '--log-level', 'error'])
    started = true
    const port = Number(command(docker, ['port', name, '8080/tcp']).trim().split(':').at(-1))
    let status
    for (let attempt = 0; attempt < 30; attempt++) {
      try {
        status = await new Promise((resolve, reject) => {
          const request = http.get({ hostname: '127.0.0.1', port,
            path: '/login/oauth2/code/entra-dev?code=synthetic-secret-code&state=synthetic-secret-state',
            headers: { Cookie: 'session=synthetic-secret-cookie', Authorization: 'Bearer synthetic-secret-token',
              Referer: 'https://example.invalid/?code=synthetic-secret-referer' },
          }, (response) => { response.resume(); response.on('end', () => resolve(response.statusCode)) })
          request.on('error', reject)
          request.setTimeout(1000, () => request.destroy(new Error('timeout')))
        })
        break
      } catch { await delay(200) }
    }
    assert.equal(status, 200)
    let logs = ''
    for (let attempt = 0; attempt < 20; attempt++) {
      logs = command(docker, ['logs', name])
      if (logs.includes('oidc-callback')) break
      await delay(200)
    }
    assert.match(logs, /oidc-callback/)
    assert.match(logs, /"response_code":\s*200/)
    assert.doesNotMatch(logs, /synthetic-secret-|[?&](code|state)=/)
  } finally {
    if (started) command(docker, ['rm', '-f', name])
    assert.equal(path.dirname(path.resolve(directory)), path.resolve(os.tmpdir()))
    assert.ok(path.basename(directory).startsWith('gscode-oidc-log-'))
    await rm(directory, { recursive: true, force: true })
  }
})
