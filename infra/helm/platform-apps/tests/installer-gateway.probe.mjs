// 실제 운영을 변경하지 않고 렌더링한 운영 HTTPRoute의 timeout을 실제 Envoy로 검증한다.
// HELM_BINARY=<helm> node infra/helm/platform-apps/tests/installer-gateway.probe.mjs
import assert from 'node:assert/strict'
import { execFileSync, spawn } from 'node:child_process'
import { createHash, randomUUID } from 'node:crypto'
import { createServer } from 'node:http'
import { cp, mkdir, readFile, writeFile } from 'node:fs/promises'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const root = fileURLToPath(new URL('../../../../', import.meta.url))
const directory = path.join(root, 'build/production-download-audit')
await mkdir(directory, { recursive: true })
const docker = process.env.DOCKER_BINARY || 'docker'
const helm = process.env.HELM_BINARY || 'helm'
const command = (binary, args) => execFileSync(binary, args, { encoding: 'utf8', windowsHide: true, stdio: ['ignore', 'pipe', 'pipe'] }).trim()
const endpoint = command(docker, ['context', 'inspect', '--format', '{{.Endpoints.docker.Host}}'])
assert.ok(endpoint.startsWith('npipe:') || endpoint.startsWith('unix:'), '로컬 Docker만 사용한다')
assert.ok(!process.env.DOCKER_HOST || process.env.DOCKER_HOST.startsWith('npipe:') || process.env.DOCKER_HOST.startsWith('unix:'))
const render = chart => command(helm, ['template', 'verification', chart, '--namespace', 'gscode',
  '--set-string', 'global.imageRegistry=registry.example.invalid', '--set-string', 'global.db.host=db.example.invalid', '--set', 'appDb.enabled=false',
  ...['auth', 'deploymentBackend', 'deploymentFrontend', 'opsBackend', 'opsFrontend'].flatMap(name => ['--set-string', 'images.' + name + '.tag=verification']),
  '--show-only', 'templates/httproutes.yaml'])
const chart = path.join(root, 'infra/helm/platform-apps')
const baselineChart = path.join(directory, 'baseline-chart')
await cp(chart, baselineChart, { recursive: true })
const original = command('git', ['-C', root, 'show', '46f29637:infra/helm/platform-apps/templates/httproutes.yaml'])
await writeFile(path.join(baselineChart, 'templates/httproutes.yaml'), original)
const current = render(chart)
const baseline = render(baselineChart)
await writeFile(path.join(directory, 'baseline-routes.yaml'), baseline)
await writeFile(path.join(directory, 'updated-routes.yaml'), current)
const routeRules = yaml => {
  const portal = yaml.replaceAll('\r\n', '\n').split(/^---\s*$/m).find(part => part.includes('\nmetadata:\n  name: portal\n'))
  assert.ok(portal)
  return [...portal.matchAll(/value: "([^"]+)"\}\}\]\n\s+backendRefs: \[\{name: ([\w-]+),[^\n]+\n(?:\s+timeouts: \{request: (\w+)\})?/g)]
    .map(([, prefix, service, timeout]) => ({ prefix, service, timeout })).filter(rule => rule.service === 'deployment-backend')
    .sort((a, b) => b.prefix.length - a.prefix.length)
}
const bytes = Buffer.alloc(1024 * 1024, 71)
bytes.write('MZ')
const hash = createHash('sha256').update(bytes).digest('hex')
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms))
const server = createServer(async (req, res) => {
  if (req.url === '/ready') { res.end('ready'); return }
  if (req.url.endsWith('/download-tickets')) {
    if (req.headers.authorization !== 'Bearer fixture-only') { res.writeHead(401); res.end(); return }
    await sleep(18000)
    if (!res.destroyed) { res.setHeader('Content-Type', 'application/json'); res.end('{"fixture":"prepared"}') }
  } else if (req.url.endsWith('/installer')) {
    let body = ''
    for await (const part of req) body += part
    if (body !== 'ticket=fixture-only') { res.writeHead(403); res.end(); return }
    res.writeHead(200, { 'Content-Type': 'application/vnd.microsoft.portable-executable', 'Content-Length': bytes.length,
      'Content-Disposition': 'attachment; filename="GSCode-Setup-1.0.0.exe"', 'X-Content-SHA256': hash })
    for (let offset = 0; offset < bytes.length && !res.destroyed; offset += 32768) {
      res.write(bytes.subarray(offset, offset + 32768)); await sleep(600)
    }
    res.end()
  } else { res.end('fixture') }
})
await new Promise(resolve => server.listen(0, '0.0.0.0', resolve))
const port = server.address().port
const names = []
async function start(label, yaml) {
  const routes = routeRules(yaml).map(rule => ({ match: { prefix: rule.prefix }, route: {
    cluster: 'fixture', ...(rule.timeout ? { timeout: rule.timeout } : {}),
  } }))
  const config = { static_resources: {
    listeners: [{ name: 'http', address: { socket_address: { address: '0.0.0.0', port_value: 8080 } }, filter_chains: [{ filters: [{
      name: 'envoy.filters.network.http_connection_manager', typed_config: {
        '@type': 'type.googleapis.com/envoy.extensions.filters.network.http_connection_manager.v3.HttpConnectionManager', stat_prefix: 'fixture',
        route_config: { name: 'routes', virtual_hosts: [{ name: 'portal', domains: ['*'], routes }] },
        http_filters: [{ name: 'envoy.filters.http.router', typed_config: { '@type': 'type.googleapis.com/envoy.extensions.filters.http.router.v3.Router' } }],
      },
    }] }] }],
    clusters: [{ name: 'fixture', connect_timeout: '2s', type: 'LOGICAL_DNS', load_assignment: { cluster_name: 'fixture', endpoints: [{ lb_endpoints: [{
      endpoint: { address: { socket_address: { address: 'host.docker.internal', port_value: port } } },
    }] }] } }],
  } }
  const file = path.join(directory, `envoy-${label}.json`)
  await writeFile(file, JSON.stringify(config))
  const name = `gscode-download-probe-${label}-${randomUUID().slice(0, 8)}`
  command(docker, ['run', '-d', '--name', name, '-p', '127.0.0.1::8080', '-v', `${file}:/etc/envoy/envoy.yaml:ro`,
    'envoyproxy/envoy:distroless-v1.39.1', '-c', '/etc/envoy/envoy.yaml', '--concurrency', '1', '--log-level', 'error'])
  names.push(name)
  const mapping = command(docker, ['port', name, '8080/tcp'])
  const address = 'http://' + mapping
  for (let attempt = 0; attempt < 100; attempt++) {
    try { if ((await fetch(address + '/api/ready')).ok) return address } catch { }
    await sleep(100)
  }
  throw new Error('Envoy fixture did not become ready')
}
function request(address, label, operation) {
  const file = path.join(directory, `${label}-${operation}.bin`)
  const args = ['--silent', '--show-error', '--max-time', '25', '--output', file, '--write-out', '%{json}', '--request', 'POST']
  if (operation === 'prepare') args.push('--header', 'Authorization: Bearer fixture-only', address + '/api/v1/plugins/gscode/download-tickets')
  else args.push('--header', 'Content-Type: application/x-www-form-urlencoded', '--data', 'ticket=fixture-only', address + '/api/v1/plugins/gscode/installer')
  return new Promise((resolve, reject) => {
    const child = spawn('curl.exe', args, { windowsHide: true, stdio: ['ignore', 'pipe', 'pipe'] })
    let output = ''
    child.stdout.on('data', part => { output += part })
    child.on('error', reject)
    child.on('close', async code => {
      try {
        const stats = JSON.parse(output)
        const content = await readFile(file)
        resolve({ label, operation, exit: code, status: stats.http_code, duration: stats.time_total,
          bytes: content.length, completeFile: operation === 'download' && createHash('sha256').update(content).digest('hex') === hash })
      } catch (error) { reject(error) }
    })
  })
}
try {
  const old = await start('baseline', baseline)
  const next = await start('updated', current)
  const results = await Promise.all([request(old, 'baseline', 'prepare'), request(next, 'updated', 'prepare'), request(old, 'baseline', 'download'), request(next, 'updated', 'download')])
  const before = results.find(row => row.label === 'baseline' && row.operation === 'prepare')
  assert.equal(before.status, 504)
  assert.equal(results.find(row => row.label === 'updated' && row.operation === 'prepare').status, 200)
  assert.equal(results.find(row => row.label === 'baseline' && row.operation === 'download').completeFile, false)
  assert.equal(results.find(row => row.label === 'updated' && row.operation === 'download').completeFile, true)
  await writeFile(path.join(directory, 'gateway-report.json'), JSON.stringify(results, null, 2))
  console.log(JSON.stringify(results, null, 2))
} finally {
  server.closeAllConnections(); server.close()
  for (const name of names) command(docker, ['rm', '-f', name])
}
