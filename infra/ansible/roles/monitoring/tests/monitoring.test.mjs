import assert from 'node:assert/strict'
import { execFileSync, spawnSync } from 'node:child_process'
import { readdirSync, readFileSync } from 'node:fs'
import { mkdir, mkdtemp, rm, writeFile } from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'
import { setTimeout as delay } from 'node:timers/promises'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

// 모니터링 역할(SSAFY EC2의 Prometheus·Loki·Grafana)의 EKS 지표 수신과 Grafana 대시보드를 검증합니다(S15P31A406-309, ADR 0032).
// 서버에는 접근하지 않습니다.
// - 대시보드 JSON(files/dashboards)과 템플릿을 읽어 데이터 소스·변수·수신 설정을 확인합니다.
// - Docker가 있으면 같은 이미지의 Prometheus·Loki·Grafana를 띄워 대시보드가 오류 없이 프로비저닝되는지,
//   패널 질의가 Prometheus·Loki에서 문법 오류 없이 실행되는지 봅니다.
const role = fileURLToPath(new URL('../', import.meta.url))
const docker = process.env.DOCKER_BINARY || 'docker'
const read = (...parts) => readFileSync(path.join(role, ...parts), 'utf8').replaceAll('\r\n', '\n')
const defaults = read('defaults', 'main.yml')
const image = (name) => defaults.match(new RegExp(`^monitoring_${name}_image: (\\S+)$`, 'm'))[1]
const run = (binary, args) => execFileSync(binary, args, {
  encoding: 'utf8', windowsHide: true, maxBuffer: 16 * 1024 * 1024, stdio: ['ignore', 'pipe', 'pipe'],
}).replaceAll('\r\n', '\n')

const dashboardDir = path.join(role, 'files', 'dashboards')
const dashboards = readdirSync(dashboardDir).filter((f) => f.endsWith('.json')).sort()
  .map((file) => ({ file, json: JSON.parse(readFileSync(path.join(dashboardDir, file), 'utf8')) }))
const panelsOf = (d) => d.json.panels.flatMap((p) => [p, ...(p.panels ?? [])])
const queries = dashboards.flatMap((d) => panelsOf(d).flatMap((p) => (p.targets ?? [])
  .map((t) => ({ dashboard: d.json.uid, panel: p.title, type: t.datasource.type, expr: t.expr, instant: t.instant === true }))))
// 변수 질의(label_values의 선택자, query_result의 식)도 Prometheus에서 실행되는지 봅니다.
const variableQueries = dashboards.flatMap((d) => d.json.templating.list
  .filter((v) => v.type === 'query' && v.datasource.type === 'prometheus')
  .map((v) => ({
    dashboard: d.json.uid, panel: '변수 ' + v.name, type: 'prometheus', instant: true,
    expr: v.definition.match(/^query_result\((.*)\)$/)?.[1] ?? v.definition.match(/^label_values\((.*),\s*\w+\)$/)[1],
  })))

// Grafana가 화면에서 채우는 변수를 질의할 수 있는 값으로 바꿉니다(모두 선택, 검색어 없음).
const interpolate = (expr) => expr
  .replaceAll('$__rate_interval', '2m').replaceAll('$__range', '1h').replaceAll('$__auto', '1m')
  .replaceAll('${search:regex}', '')
  .replace(/\$(node|namespace|app_id|app|env|source|level)\b/g, '.*')

test('대시보드 세 개는 Grafana 13 형식이고 uid가 겹치지 않으며 GSCode 데이터 소스 uid로만 읽는다', () => {
  assert.deepEqual(dashboards.map((d) => d.file), ['app-metrics.json', 'eks-infra.json', 'logs.json'])
  assert.deepEqual(dashboards.map((d) => d.json.uid), ['gscode-app-metrics', 'gscode-eks-infra', 'gscode-logs'])
  for (const d of dashboards) {
    assert.equal(d.json.schemaVersion, 42, d.file)
    assert.equal(d.json.id, undefined, d.file + ': id는 Grafana가 정합니다')
    assert.ok(d.json.tags.includes('gscode'), d.file)
    const ids = panelsOf(d).map((p) => p.id)
    assert.equal(new Set(ids).size, ids.length, d.file + ': 패널 id가 겹칩니다')
    for (const p of panelsOf(d)) {
      assert.ok(p.gridPos.x + p.gridPos.w <= 24, `${d.file} ${p.title}: 화면 너비(24)를 넘습니다`)
    }
    // 데이터 소스는 uid로만 가리킵니다(grafana-datasources.yaml.j2의 gscode-prometheus·gscode-loki).
    const refs = JSON.stringify(d.json).match(/"datasource":\{[^}]*\}/g)
    for (const ref of refs) {
      assert.match(ref, /^"datasource":\{"type":"(prometheus","uid":"gscode-prometheus|loki","uid":"gscode-loki|grafana","uid":"-- Grafana --)"\}$/, d.file)
    }
  }
  const datasources = read('templates', 'grafana-datasources.yaml.j2')
  assert.match(datasources, /uid: gscode-prometheus\n\s+type: prometheus/)
  assert.match(datasources, /uid: gscode-loki\n\s+type: loki/)
})

test('EKS 지표 질의는 cluster="gscode-eks"로 고르고, 앱 지표는 수집 대상 목록 job과 app_id·env로 고른다', () => {
  const prom = queries.filter((q) => q.type === 'prometheus')
  for (const q of prom) {
    for (const selector of q.expr.match(/\b(kube_\w+|container_\w+|prometheus_remote_storage_\w+|up)\{[^}]*\}/g) ?? []) {
      if (selector.startsWith('up{') && q.dashboard === 'gscode-app-metrics') continue
      assert.match(selector, /cluster="gscode-eks"/, `${q.dashboard} ${q.panel}: ${selector}`)
    }
  }
  for (const q of prom.filter((q) => q.dashboard === 'gscode-app-metrics' && /http_server|jvm_|process_cpu/.test(q.expr))) {
    assert.match(q.expr, /job="gscode-apps",app_id=~"\$app_id",env=~"\$env"/, q.panel)
  }
  // 요청 지표에서 헬스체크·지표 수집 요청은 뺍니다(운영 관리와 같은 조건).
  for (const q of prom.filter((q) => q.expr.includes('http_server_requests'))) {
    assert.match(q.expr, /uri!~"\/actuator\.\*"/, q.panel)
  }
})

test('EKS 인프라는 개요 아래에 노드 그룹별 pod 수와 앱 pod 수를 보여 준다', () => {
  const eks = dashboards.find((d) => d.json.uid === 'gscode-eks-infra')
  const panel = (title) => panelsOf(eks).find((p) => p.title === title)
  // 노드 그룹은 수집기가 kube_node_labels에 붙인 nodegroup 라벨(platform·service)로 나눕니다(metrics-collector/externalsecret.yaml).
  for (const title of ['노드 그룹별 실행 중 pod', '노드 그룹별 pod 상한 사용률', '노드 그룹별 pod 수 추이']) {
    const p = panel(title)
    assert.ok(p, title)
    assert.ok(p.gridPos.y < panel('노드').gridPos.y, title + ': 노드 칸보다 위에 둡니다')
    assert.match(p.targets[0].expr, /^sum by \(nodegroup\) \(\(kube_pod_status_phase\{[^}]*\} == 1\) \* on \(namespace, pod\) group_left \(node\) kube_pod_info\{[^}]*\} \* on \(node\) group_left \(nodegroup\) kube_node_labels\{cluster="gscode-eks"\}\)/, title)
    assert.equal(p.targets[0].legendFormat, '{{nodegroup}}', title)
  }
  assert.match(panel('노드 그룹별 pod 상한 사용률').targets[0].expr, /kube_node_status_allocatable\{cluster="gscode-eks",resource="pods"\}/)
  assert.match(panel('노드 그룹별 pod 수 추이').targets[0].expr, /namespace=~"\$namespace"[^}]*\}.*node=~"\$node"/)
  assert.equal(panel('노드 그룹별 노드 수').targets[0].expr, 'count by (nodegroup) (kube_node_labels{cluster="gscode-eks"})')
  // 노드 수 변화는 Cluster Autoscaler가 늘리고 줄인 시점을 보려고 계단형으로 그립니다(S15P31A406-481).
  const nodes = panel('노드 그룹별 노드 수 변화')
  assert.ok(nodes.gridPos.y < panel('노드').gridPos.y, '노드 그룹별 노드 수 변화: 노드 칸보다 위에 둡니다')
  assert.deepEqual(nodes.targets.map((t) => [t.expr, t.legendFormat]), [
    ['count by (nodegroup) (kube_node_labels{cluster="gscode-eks"})', '{{nodegroup}}'],
    ['count(kube_node_labels{cluster="gscode-eks"})', '전체'],
  ])
  assert.equal(nodes.fieldConfig.defaults.custom.lineInterpolation, 'stepAfter')
  // 사용자 앱은 app-<프로젝트 ID> 네임스페이스입니다.
  assert.match(panel('실행 중 앱 pod').targets[0].expr, /namespace=~"app-\.\*",phase="Running"/)
  assert.deepEqual(panel('앱별 pod 수').targets.map((t) => t.expr.match(/^sum by \(namespace, app_id\) \((kube_pod_status_\w+)\{[^}]*namespace=~"app-\.\*",namespace=~"\$namespace"/)?.[1]),
    ['kube_pod_status_phase', 'kube_pod_status_ready'])
})

test('로그 대시보드는 플랫폼 앱(namespace·app)과 사용자 앱(app_id·source)을 같은 선택자로 보고, 모두 선택은 라벨이 없는 스트림도 맞춘다', () => {
  const logs = dashboards.find((d) => d.json.uid === 'gscode-logs').json
  const variables = Object.fromEntries(logs.templating.list.map((v) => [v.name, v]))
  assert.deepEqual(Object.keys(variables), ['namespace', 'app', 'app_id', 'source', 'level', 'search'])
  for (const name of ['namespace', 'app', 'app_id', 'source', 'level']) {
    assert.equal(variables[name].includeAll, true, name)
    // Grafana 기본값(선택지를 모두 이은 정규식)은 그 라벨이 없는 스트림을 빼므로, .*로 둡니다.
    assert.equal(variables[name].allValue, '.*', name)
  }
  assert.equal(variables.search.type, 'textbox')
  const loki = queries.filter((q) => q.type === 'loki')
  assert.equal(loki.length, 4)
  for (const q of loki) {
    assert.match(q.expr, /\{job="eks", namespace=~"\$namespace", app=~"\$app", app_id=~"\$app_id", source=~"\$source", level=(~"\$level"|"error")\} \|~ `\(\?i\)\$\{search:regex\}`/, q.panel)
  }
  assert.deepEqual(panelsOf({ json: logs }).filter((p) => p.type === 'logs').map((p) => p.title), ['로그', '오류만'])
})

test('앱 선택 변수는 수집 대상 목록의 도메인을 보여 주고, EKS에만 있는 앱은 프로젝트 ID를 보여 준다', () => {
  const app = dashboards.find((d) => d.json.uid === 'gscode-app-metrics').json
  const variable = app.templating.list.find((v) => v.name === 'app_id')
  const regex = new RegExp(variable.regex.slice(1, -1))
  // Grafana의 query_result 결과 한 줄 모양입니다.
  assert.deepEqual({ ...'{app="oil-stock", app_id="3"} 1 1730000000000'.match(regex).groups }, { text: 'oil-stock', value: '3' })
  assert.deepEqual({ ...'{app_id="7"} 1 1730000000000'.match(regex).groups }, { text: undefined, value: '7' })
  assert.equal(variable.allValue, '.*')
})

test('앱 지표 대시보드는 데이터가 없을 때 앱 지표 수집 켜는 문서를 안내한다', () => {
  const app = dashboards.find((d) => d.json.uid === 'gscode-app-metrics').json
  const help = app.panels.find((p) => p.type === 'text')
  assert.equal(help.title, '데이터가 없으면')
  assert.match(help.options.content, /monitoring_metrics_targets_url/)
  assert.match(help.options.content, /infra\/ansible\/README\.md#앱-지표-수집-켜기/)
  assert.match(read('..', '..', 'README.md'), /^### 앱 지표 수집 켜기$/m)
})

test('Prometheus는 remote_write를 받고, proxy는 지표 전송 계정의 POST /api/v1/write만 넘긴다', () => {
  const compose = read('templates', 'compose.yaml.j2')
  assert.match(compose, /- --web\.enable-remote-write-receiver\n/)
  assert.match(compose, /- \.\/proxy\/metrics-push\.htpasswd:\/etc\/nginx\/metrics-push\.htpasswd:ro/)
  const nginx = read('templates', 'nginx.conf.j2')
  const prometheusServer = nginx.match(/listen 9090 ssl;\n([\s\S]*?)\n  \}\n/)[1]
  assert.match(prometheusServer, /location = \/api\/v1\/write \{\n\s+auth_basic "GSCode Prometheus";\n\s+auth_basic_user_file \/etc\/nginx\/metrics-push\.htpasswd;\n\s+limit_except POST \{\n\s+deny all;\n\s+\}/)
  // 조회 계정은 그대로 GET만 됩니다.
  assert.match(prometheusServer, /location \/ \{\n\s+auth_basic "GSCode Prometheus";\n\s+auth_basic_user_file \/etc\/nginx\/query\.htpasswd;\n\s+limit_except GET \{/)
  assert.match(defaults, /^monitoring_metrics_push_username: gscode-metrics-collector$/m)

  const tasks = read('tasks', 'main.yml')
  assert.match(tasks, /- monitoring_metrics_push_password\n/)
  assert.match(tasks, /monitoring_passwords \| unique \| length == monitoring_passwords \| length/)
  assert.match(tasks, /\{ name: metrics-push, username: "\{\{ monitoring_metrics_push_username \}\}", password: "\{\{ monitoring_metrics_push_password \}\}" \}/)
  assert.match(tasks, /- \{ method: POST, url: "https:\/\/127\.0\.0\.1:\{\{ monitoring_prometheus_port \}\}\/api\/v1\/write" \}/)
  // 대시보드 파일은 공급자가 읽는 폴더로 복사합니다.
  assert.match(tasks, /src: dashboards\/\n\s+dest: "\{\{ monitoring_dir \}\}\/grafana\/provisioning\/dashboards\/gscode\/"/)
  assert.match(read('templates', 'grafana-dashboards.yaml.j2'), /path: \/etc\/grafana\/provisioning\/dashboards\/gscode\n/)
})

const dockerReady = spawnSync(docker, ['info'], { stdio: 'ignore', windowsHide: true }).status === 0

test('패널의 PromQL은 promtool 문법 검사를 통과한다', { skip: !dockerReady && 'Docker가 없어 건너뜁니다' }, async (t) => {
  const work = await mkdtemp(path.join(os.tmpdir(), 'gscode-dashboards-'))
  t.after(() => rm(work, { recursive: true, force: true }))
  const prom = [...queries, ...variableQueries].filter((q) => q.type === 'prometheus')
  const rules = 'groups:\n  - name: dashboards\n    rules:\n' + prom.map((q, i) =>
    `      - record: gscode:panel_${i}\n        expr: ${JSON.stringify(interpolate(q.expr))}\n`).join('')
  await writeFile(path.join(work, 'rules.yml'), rules)
  const result = spawnSync(docker, ['run', '--rm', '--entrypoint', 'promtool', '-v', work + ':/work:ro', image('prometheus'),
    'check', 'rules', '/work/rules.yml'], { encoding: 'utf8', windowsHide: true })
  assert.equal(result.status, 0, result.stdout + result.stderr)
  assert.match(result.stdout, new RegExp(`SUCCESS: ${prom.length} rules found`))
})

// Ansible 템플릿의 변수 자리를 시험 값으로 채웁니다.
const fill = (template, values) => template.replace(/\{\{ (\w+) \}\}/g, (_, name) => {
  assert.ok(name in values, name + ' 값이 없습니다')
  return values[name]
})

test('Grafana가 대시보드를 오류 없이 프로비저닝하고, 패널 질의가 Prometheus·Loki에서 실행된다',
  { skip: !dockerReady && 'Docker가 없어 건너뜁니다', timeout: 300_000 }, async (t) => {
    const work = await mkdtemp(path.join(os.tmpdir(), 'gscode-grafana-'))
    t.after(() => rm(work, { recursive: true, force: true }))
    const provisioning = path.join(work, 'provisioning')
    await mkdir(path.join(provisioning, 'datasources'), { recursive: true })
    await mkdir(path.join(provisioning, 'dashboards', 'gscode'), { recursive: true })
    // tasks/main.yml이 만드는 빈 폴더입니다. 없으면 Grafana가 오류 로그를 남깁니다.
    const folders = read('tasks', 'main.yml').match(/\/grafana\/provisioning\/(\w+)"\n/g).map((m) => m.match(/provisioning\/(\w+)/)[1])
    assert.deepEqual(folders.sort(), ['alerting', 'dashboards', 'datasources', 'plugins'])
    for (const folder of folders) await mkdir(path.join(provisioning, folder), { recursive: true })
    await writeFile(path.join(provisioning, 'datasources', 'gscode.yaml'), fill(read('templates', 'grafana-datasources.yaml.j2'),
      { ansible_managed: 'test', monitoring_prometheus_scrape_interval: '30s' }))
    await writeFile(path.join(provisioning, 'dashboards', 'gscode.yaml'), fill(read('templates', 'grafana-dashboards.yaml.j2'), { ansible_managed: 'test' }))
    for (const d of dashboards) await writeFile(path.join(provisioning, 'dashboards', 'gscode', d.file), JSON.stringify(d.json))

    // Compose와 같은 서비스 이름(prometheus, loki)으로 띄워 데이터 소스 주소가 그대로 맞게 합니다.
    const network = 'gscode-grafana-test-' + process.pid
    run(docker, ['network', 'create', network])
    t.after(() => spawnSync(docker, ['network', 'rm', network], { stdio: 'ignore', windowsHide: true }))
    const start = (name, args) => {
      run(docker, ['run', '-d', '--name', `${network}-${name}`, '--network', network, '--network-alias', name, ...args])
      t.after(() => spawnSync(docker, ['rm', '-f', `${network}-${name}`], { stdio: 'ignore', windowsHide: true }))
    }
    start('prometheus', [image('prometheus'), '--config.file=/etc/prometheus/prometheus.yml', '--web.enable-remote-write-receiver'])
    start('loki', [image('loki'), '-config.file=/etc/loki/local-config.yaml'])
    start('grafana', ['-p', '127.0.0.1::3000', '-e', 'GF_SECURITY_ADMIN_PASSWORD=admin-password-for-test',
      '-v', provisioning + ':/etc/grafana/provisioning:ro', image('grafana')])
    const port = run(docker, ['port', `${network}-grafana`, '3000']).trim().split('\n')[0].split(':').pop()
    const auth = 'Basic ' + Buffer.from('admin:admin-password-for-test').toString('base64')
    const api = async (pathname, init = {}) => {
      const res = await fetch(`http://127.0.0.1:${port}${pathname}`, { ...init, headers: { Authorization: auth, 'Content-Type': 'application/json', ...init.headers } })
      return { status: res.status, body: await res.json().catch(() => null) }
    }

    let found = []
    const deadline = Date.now() + 120_000
    while (Date.now() < deadline) {
      const res = await api('/api/search?folderUIDs=gscode').catch(() => null)
      found = res?.status === 200 ? res.body : []
      if (found.length === dashboards.length) break
      await delay(2000)
    }
    const logs = spawnSync(docker, ['logs', `${network}-grafana`], { encoding: 'utf8', windowsHide: true })
    const grafanaLog = logs.stdout + logs.stderr
    assert.deepEqual(found.map((d) => d.uid).sort(), ['gscode-app-metrics', 'gscode-eks-infra', 'gscode-logs'], grafanaLog)
    const provisioningErrors = grafanaLog.split('\n').filter((line) => /level=error/.test(line) && /provisioning|dashboard/i.test(line))
    assert.deepEqual(provisioningErrors, [])
    const saved = await api('/api/dashboards/uid/gscode-eks-infra')
    assert.match(saved.body.meta.provisionedExternalId, /eks-infra\.json$/, JSON.stringify(saved.body.meta))
    assert.equal(saved.body.meta.folderUid, 'gscode')
    // 화면에서 고쳐 저장할 수 있습니다(allowUiUpdates라 Grafana가 provisioned로 잠그지 않음, 원본은 파일).
    assert.equal(saved.body.meta.provisioned, false)
    assert.equal(saved.body.meta.canSave, true)

    // Loki가 준비될 때까지 기다립니다(링 준비에 15초가량 걸림).
    for (const uid of ['gscode-prometheus', 'gscode-loki']) {
      const until = Date.now() + 90_000
      let health
      while (Date.now() < until) {
        health = await api(`/api/datasources/uid/${uid}/health`)
        if (health.status === 200) break
        await delay(3000)
      }
      assert.equal(health.status, 200, uid + ' ' + JSON.stringify(health.body))
    }

    const now = Date.now()
    const failures = []
    for (const q of [...queries, ...variableQueries]) {
      const query = q.type === 'prometheus'
        ? { refId: 'A', datasource: { type: 'prometheus', uid: 'gscode-prometheus' }, expr: interpolate(q.expr), instant: q.instant, range: !q.instant, intervalMs: 30_000, maxDataPoints: 500 }
        : { refId: 'A', datasource: { type: 'loki', uid: 'gscode-loki' }, expr: interpolate(q.expr), queryType: 'range', intervalMs: 60_000, maxDataPoints: 500, maxLines: 10 }
      const body = JSON.stringify({ from: String(now - 3_600_000), to: String(now), queries: [query] })
      // Grafana 13은 시작한 뒤 기본 데이터 소스 플러그인(Prometheus·Loki 등)을 grafana.com에서 받아 갱신하고,
      // 그동안 그 플러그인의 질의는 404(plugin.notRegistered)입니다. 갱신이 끝날 때까지 다시 묻습니다.
      let res
      for (const until = Date.now() + 120_000; Date.now() < until; await delay(3000)) {
        res = await api('/api/ds/query', { method: 'POST', body })
        if (res.body?.messageId !== 'plugin.notRegistered') break
      }
      const result = res.body?.results?.A
      if (res.status !== 200 || result?.error) failures.push(`${q.dashboard} ${q.panel}: ${res.status} ${result?.error ?? JSON.stringify(res.body)}\n  ${query.expr}`)
    }
    assert.deepEqual(failures, [])
  })
