import assert from 'node:assert/strict'
import { execFileSync, spawnSync } from 'node:child_process'
import { mkdtempSync, readFileSync, rmSync } from 'node:fs'
import { mkdtemp, rm, writeFile } from 'node:fs/promises'
import http from 'node:http'
import os from 'node:os'
import path from 'node:path'
import { setTimeout as delay } from 'node:timers/promises'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

// 운영 EKS 지표 수집기(ADR 0032)를 검증합니다. 공유 클러스터·Prometheus에는 접근하지 않습니다.
// - 차트(prometheus-community/prometheus)를 values.yaml로 렌더링해 Agent 모드·자원·권한을 확인하고, kustomize(Namespace·RBAC·ExternalSecret)를 확인합니다.
// - Docker가 있으면 ExternalSecret 템플릿의 Prometheus 설정을 promtool로 검사하고, 그 설정 그대로 Agent를 띄워
//   가짜 kubelet·kube-state-metrics를 수집해 EC2와 같은 Prometheus(remote_write 수신)로 보낸 뒤 남는 시계열·라벨을 봅니다.
//   노드 목록(kubernetes_sd) 대신 같은 메타 라벨을 단 static_configs를, HTTPS·토큰 대신 HTTP를 씁니다.
const dir = fileURLToPath(new URL('../', import.meta.url))
const root = fileURLToPath(new URL('../../../../../', import.meta.url))
const helm = process.env.HELM_BINARY || 'helm'
const kubectl = process.env.KUBECTL_BINARY || 'kubectl'
const docker = process.env.DOCKER_BINARY || 'docker'
// bootstrap.sh의 METRICS_CHART_VERSION과 같습니다. 이미지는 차트의 appVersion(v3.15.1)입니다.
const chartVersion = '29.39.0'
const agentImage = 'quay.io/prometheus/prometheus:v3.15.1'
// EC2 Prometheus(infra/ansible/roles/monitoring)의 이미지와 수집 간격입니다.
const monitoringDefaults = readFileSync(path.join(root, 'infra/ansible/roles/monitoring/defaults/main.yml'), 'utf8')
const receiverImage = monitoringDefaults.match(/^monitoring_prometheus_image: (\S+)$/m)[1]
const ec2ScrapeInterval = monitoringDefaults.match(/^monitoring_prometheus_scrape_interval: (\S+)$/m)[1]

const run = (binary, args, env = process.env) => execFileSync(binary, args, {
  env, encoding: 'utf8', windowsHide: true, maxBuffer: 16 * 1024 * 1024, stdio: ['ignore', 'pipe', 'pipe'],
}).replaceAll('\r\n', '\n')

const documents = (yaml) => yaml.split(/^---\s*$/m)
const find = (yaml, kind, name) => documents(yaml).find((part) => part.includes('\nkind: ' + kind + '\n') &&
  new RegExp('^  name: ' + name + '$', 'm').test(part))

// 각자의 helm repo 설정과 섞이지 않게 빈 저장소 설정·캐시로 차트를 받습니다.
const helmHome = mkdtempSync(path.join(os.tmpdir(), 'gscode-helm-'))
process.on('exit', () => rmSync(helmHome, { recursive: true, force: true }))
const helmEnv = { ...process.env, HELM_REPOSITORY_CONFIG: path.join(helmHome, 'repositories.yaml'),
  HELM_REPOSITORY_CACHE: path.join(helmHome, 'cache'), HELM_CACHE_HOME: path.join(helmHome, 'cache') }
const rendered = run(helm, ['template', 'metrics-collector', 'prometheus', '--repo', 'https://prometheus-community.github.io/helm-charts',
  '--version', chartVersion, '--namespace', 'monitoring', '-f', path.join(dir, 'values.yaml')], helmEnv)

// ExternalSecret 템플릿의 prometheus.yml(블록 문자열)을 꺼내고, ExternalSecret이 채울 값을 넣습니다.
const externalSecret = readFileSync(path.join(dir, 'externalsecret.yaml'), 'utf8').replaceAll('\r\n', '\n')
const template = externalSecret.match(/^ {8}prometheus\.yml: \|\n((?: {10}.*\n|\n)*)/m)[1]
  .split('\n').map((line) => line.slice(10)).join('\n')
const renderConfig = (url) => template.replace('{{ .url | trimSuffix "/" }}', url.replace(/\/$/, ''))
const config = renderConfig('https://monitoring.example.invalid:9090/')

test('Agent는 고정한 이미지로 pod 하나만 Agent 모드로 뜨고, 설정은 ExternalSecret이 만든 Secret에서 읽는다', () => {
  const agent = find(rendered, 'Deployment', 'metrics-agent')
  assert.ok(agent)
  assert.match(agent, /image: "quay\.io\/prometheus\/prometheus:v3\.15\.1"/)
  assert.match(agent, /replicas: 1\n/)
  assert.match(agent, /args:\n\s*\n\s+- --agent\n\s+- --config\.file=\/etc\/config\/prometheus\.yml\n\s+- --storage\.agent\.path=\/data\n\s+- --storage\.agent\.retention\.max-time=2h\n\s+- --web\.enable-lifecycle\n/)
  // TSDB 저장(보관 기간)은 쓰지 않습니다.
  assert.doesNotMatch(agent, /storage\.tsdb/)
  assert.match(agent, /- name: config-volume\n\s+secret:\n\s+secretName: metrics-agent-config/)
  assert.match(agent, /emptyDir:\n\s+sizeLimit: 1Gi/)
  assert.match(agent, /requests:\n\s+cpu: 50m\n\s+memory: 128Mi/)
  assert.match(agent, /limits:\n\s+memory: 384Mi/)
  assert.match(agent, /nodeSelector:\n\s+gscode\.kr\/zone: platform/)
  assert.match(agent, /serviceAccountName: metrics-agent/)
  assert.match(agent, /readOnlyRootFilesystem: true/)
  // 설정 Secret이 바뀌면 sidecar가 다시 읽게 합니다.
  assert.match(agent, /--reload-url=http:\/\/127\.0\.0\.1:9090\/-\/reload/)
  assert.doesNotMatch(agent, /tolerations/)
  // 차트의 넓은 ClusterRole·ConfigMap 설정·노드 DaemonSet·Alertmanager·Pushgateway는 만들지 않습니다.
  assert.equal(find(rendered, 'ClusterRole', 'metrics-agent'), undefined)
  assert.equal(find(rendered, 'ConfigMap', 'metrics-agent'), undefined)
  assert.doesNotMatch(rendered, /kind: DaemonSet|node-exporter|alertmanager|pushgateway/)
})

test('kube-state-metrics는 노드·pod·Deployment만 읽고 대시보드가 쓰는 지표만 낸다', () => {
  const ksm = find(rendered, 'Deployment', 'kube-state-metrics')
  assert.ok(ksm)
  assert.match(ksm, /image: registry\.k8s\.io\/kube-state-metrics\/kube-state-metrics:v2\.20\.0/)
  assert.match(ksm, /- --resources=nodes,pods,deployments\n/)
  assert.match(ksm, /- --metric-allowlist=kube_node_info,kube_node_status_condition,kube_node_status_capacity,kube_node_status_allocatable,kube_pod_status_phase,kube_pod_status_ready,kube_pod_container_status_restarts_total,kube_pod_container_status_waiting_reason,kube_pod_container_resource_requests,kube_pod_container_resource_limits,kube_deployment_spec_replicas,kube_deployment_status_replicas_available,kube_pod_info,kube_node_labels\n/)
  // 노드 라벨은 노드 그룹 하나만 냅니다.
  assert.match(ksm, /- --metric-labels-allowlist=nodes=\[eks\.amazonaws\.com\/nodegroup\]\n/)
  assert.match(ksm, /requests:\n\s+cpu: 10m\n\s+memory: 32Mi/)
  assert.match(ksm, /nodeSelector:\n\s+gscode\.kr\/zone: platform/)
  // Agent가 static_configs로 부르는 Service 주소(kube-state-metrics.monitoring.svc:8080)입니다.
  assert.match(find(rendered, 'Service', 'kube-state-metrics'), /port: 8080/)
  const role = find(rendered, 'ClusterRole', 'kube-state-metrics').replace(/\s+/g, ' ')
  assert.match(role, /rules: - apiGroups: \["apps"\] resources: - deployments verbs: \["list", "watch"\] - apiGroups: \[""\] resources: - nodes verbs: \["list", "watch"\] - apiGroups: \[""\] resources: - pods verbs: \["list", "watch"\] $/)
})

test('kustomize는 monitoring Namespace, 노드 지표만 읽는 권한, Parameter Store 값으로 설정을 만드는 ExternalSecret을 만든다', () => {
  const yaml = run(kubectl, ['kustomize', dir])
  assert.ok(find(yaml, 'Namespace', 'monitoring'))
  const role = find(yaml, 'ClusterRole', 'metrics-agent').replace(/\s+/g, ' ')
  assert.match(role, /rules: - apiGroups: - "" resources: - nodes verbs: - list - watch - apiGroups: - "" resources: - nodes\/metrics verbs: - get $/)
  assert.doesNotMatch(role, /nodes\/proxy|secrets|pods/)
  const binding = find(yaml, 'ClusterRoleBinding', 'metrics-agent')
  assert.match(binding, /kind: ServiceAccount\n\s+name: metrics-agent\n\s+namespace: monitoring/)
  const secret = find(yaml, 'ExternalSecret', 'metrics-agent-config')
  assert.ok(secret)
  assert.match(secret, /namespace: monitoring/)
  assert.match(secret, /kind: ClusterSecretStore\n\s+name: gscode-parameter-store/)
  assert.match(secret, /key: \/gscode\/prod\/ops\/prometheus-url/)
  assert.match(secret, /key: \/gscode\/prod\/monitoring\/metrics-push-password/)
  assert.match(secret, /password: '\{\{ \.password \}\}'/)
  // values.yaml은 kustomize 리소스가 아니고, 서버 주소는 저장소에 없습니다.
  assert.doesNotMatch(yaml, /kube-state-metrics:\n\s+enabled/)
  assert.doesNotMatch(yaml + rendered, /gscode\.co\.kr|ssafy\.io/)
})

test('설정은 30초마다 수집해 cluster 라벨을 붙여 전송 계정으로 EC2 Prometheus에 보낸다', () => {
  assert.equal(ec2ScrapeInterval, '30s')
  assert.match(config, /global:\n  scrape_interval: 30s\n  scrape_timeout: 10s\n  external_labels:\n    cluster: gscode-eks\n/)
  assert.match(config, /- url: 'https:\/\/monitoring\.example\.invalid:9090\/api\/v1\/write'\n\s+basic_auth:\n\s+username: gscode-metrics-collector\n\s+password_file: \/etc\/config\/password/)
  assert.match(config, /batch_send_deadline: 30s/)
  assert.match(config, /metadata_config:\n\s+send: false/)
  // Agent 모드에서 쓸 수 없는 규칙·알림 설정은 없습니다.
  assert.doesNotMatch(config, /rule_files|alerting:/)
  // 템플릿 자리(.url)는 한 곳뿐이고, 비밀번호는 설정 파일이 아니라 password 키 파일로 둡니다.
  assert.doesNotMatch(config, /\{\{/)
  const jobs = [...config.matchAll(/- job_name: (\S+)/g)].map((m) => m[1])
  assert.deepEqual(jobs, ['kubernetes-cadvisor', 'kubernetes-kubelet', 'kube-state-metrics', 'metrics-agent'])
})

const dockerReady = spawnSync(docker, ['info'], { stdio: 'ignore', windowsHide: true }).status === 0

test('promtool이 Agent 모드 설정으로 통과시킨다', { skip: !dockerReady && 'Docker가 없어 건너뜁니다' }, async (t) => {
  const work = await mkdtemp(path.join(os.tmpdir(), 'gscode-metrics-agent-'))
  t.after(() => rm(work, { recursive: true, force: true }))
  await writeFile(path.join(work, 'prometheus.yml'), config)
  await writeFile(path.join(work, 'password'), 'push-secret')
  await writeFile(path.join(work, 'token'), 'token')
  await writeFile(path.join(work, 'ca.crt'), '')
  const result = spawnSync(docker, ['run', '--rm', '--entrypoint', 'promtool',
    '-v', work + ':/etc/config:ro', '-v', work + ':/var/run/secrets/kubernetes.io/serviceaccount:ro',
    agentImage, 'check', 'config', '--agent', '/etc/config/prometheus.yml'], { encoding: 'utf8', windowsHide: true })
  assert.equal(result.status, 0, result.stdout + result.stderr)
  assert.match(result.stdout + result.stderr, /SUCCESS/)
})

// 노드 kubelet(cAdvisor·자체 지표)과 kube-state-metrics가 내는 모양의 지표입니다.
const node = 'ip-10-0-1-23.ap-northeast-2.compute.internal'
const containerScope = (id) => '/kubepods.slice/kubepods-burstable.slice/kubepods-burstable-pod1.slice/cri-containerd-' + id + '.scope'
const cadvisorSeries = [
  { container: '', id: '/', image: '', name: '', namespace: '', pod: '' },
  { container: '', id: '/kubepods.slice', image: '', name: '', namespace: '', pod: '' },
  { container: '', id: '/system.slice/kubelet.service', image: '', name: '', namespace: '', pod: '' },
  { container: '', id: '/kubepods.slice/kubepods-burstable.slice/kubepods-burstable-pod1.slice', image: '', name: '', namespace: 'app-3', pod: 'oil-stock-3-r1-abcde' },
  { container: 'POD', id: containerScope('p'.repeat(64)), image: 'registry.k8s.io/pause:3.10', name: 'p'.repeat(64), namespace: 'app-3', pod: 'oil-stock-3-r1-abcde' },
  { container: 'app', id: containerScope('a'.repeat(64)), image: '123456789012.dkr.ecr.ap-northeast-2.amazonaws.com/apps/oil-stock-3@sha256:' + 'a'.repeat(64), name: 'a'.repeat(64), namespace: 'app-3', pod: 'oil-stock-3-r1-abcde' },
  { container: 'auth', id: containerScope('b'.repeat(64)), image: '123456789012.dkr.ecr.ap-northeast-2.amazonaws.com/gscode/auth:6c10a8af', name: 'b'.repeat(64), namespace: 'gscode', pod: 'auth-6d8f9c7b5-xyz12' },
]
const labels = (obj) => '{' + Object.entries(obj).map(([k, v]) => `${k}="${v}"`).join(',') + '}'
const cadvisor = [
  '# TYPE container_cpu_usage_seconds_total counter',
  ...cadvisorSeries.map((s, i) => 'container_cpu_usage_seconds_total' + labels({ ...s, cpu: 'total' }) + ' ' + (100 + i)),
  '# TYPE container_memory_working_set_bytes gauge',
  ...cadvisorSeries.map((s, i) => 'container_memory_working_set_bytes' + labels(s) + ' ' + (1e6 * (i + 1))),
  '# TYPE container_fs_usage_bytes gauge',
  'container_fs_usage_bytes' + labels(cadvisorSeries[5]) + ' 4096',
  '# TYPE machine_cpu_cores gauge',
  'machine_cpu_cores{boot_id="x",machine_id="y",system_uuid="z"} 2',
].join('\n') + '\n'
const kubelet = [
  '# TYPE kubelet_running_pods gauge', 'kubelet_running_pods 12',
  '# TYPE kubelet_volume_stats_used_bytes gauge', 'kubelet_volume_stats_used_bytes{namespace="gscode",persistentvolumeclaim="redis-data"} 1024',
  '# TYPE kubelet_volume_stats_capacity_bytes gauge', 'kubelet_volume_stats_capacity_bytes{namespace="gscode",persistentvolumeclaim="redis-data"} 1073741824',
  '# TYPE kubelet_http_requests_total counter', 'kubelet_http_requests_total{method="GET",path="metrics"} 5',
  '# TYPE rest_client_requests_total counter', 'rest_client_requests_total{code="200",host="x",method="GET"} 9',
].join('\n') + '\n'
const ksm = [
  `kube_node_info{node="${node}",kernel_version="6.1",os_image="Amazon Linux 2023",internal_ip="10.0.1.23"} 1`,
  `kube_node_status_condition{node="${node}",condition="Ready",status="true"} 1`,
  `kube_node_status_condition{node="${node}",condition="Ready",status="false"} 0`,
  `kube_node_status_condition{node="${node}",condition="MemoryPressure",status="false"} 1`,
  `kube_node_status_capacity{node="${node}",resource="cpu",unit="core"} 2`,
  `kube_node_status_capacity{node="${node}",resource="memory",unit="byte"} 4024094720`,
  `kube_node_status_capacity{node="${node}",resource="ephemeral_storage",unit="byte"} 53675536384`,
  `kube_node_status_allocatable{node="${node}",resource="cpu",unit="core"} 1.93`,
  `kube_node_status_allocatable{node="${node}",resource="pods",unit="integer"} 110`,
  `kube_node_status_allocatable{node="${node}",resource="ephemeral_storage",unit="byte"} 48307982735`,
  `kube_node_labels{node="${node}",label_eks_amazonaws_com_nodegroup="service-20261023012345678900000002"} 1`,
  'kube_pod_status_phase{namespace="app-3",pod="oil-stock-3-r1-abcde",uid="u1",phase="Running"} 1',
  'kube_pod_status_phase{namespace="app-3",pod="oil-stock-3-r1-abcde",uid="u1",phase="Failed"} 0',
  `kube_pod_info{namespace="app-3",pod="oil-stock-3-r1-abcde",uid="u1",host_ip="10.0.1.23",pod_ip="10.0.1.77",node="${node}",created_by_kind="ReplicaSet",created_by_name="oil-stock-3-r1-7c9d8f6b5",priority_class="",host_network="false"} 1`,
  'kube_pod_status_ready{namespace="gscode",pod="auth-6d8f9c7b5-xyz12",uid="u2",condition="false"} 1',
  'kube_pod_container_status_restarts_total{namespace="gscode",pod="auth-6d8f9c7b5-xyz12",uid="u2",container="auth"} 3',
  `kube_pod_container_resource_requests{namespace="app-3",pod="oil-stock-3-r1-abcde",uid="u1",container="app",node="${node}",resource="cpu",unit="core"} 0.1`,
  `kube_pod_container_resource_requests{namespace="app-3",pod="oil-stock-3-r1-abcde",uid="u1",container="app",node="${node}",resource="ephemeral_storage",unit="byte"} 1000`,
  `kube_pod_container_resource_limits{namespace="app-3",pod="oil-stock-3-r1-abcde",uid="u1",container="app",node="${node}",resource="memory",unit="byte"} 536870912`,
  'kube_deployment_spec_replicas{namespace="gscode",deployment="auth"} 2',
  'kube_deployment_status_replicas_available{namespace="gscode",deployment="auth"} 1',
].join('\n') + '\n'

const serve = async (t, routes) => {
  const server = http.createServer((req, res) => {
    const body = routes[req.url]
    if (body === undefined) return res.writeHead(404).end()
    res.writeHead(200, { 'Content-Type': 'text/plain; version=0.0.4' }).end(body)
  })
  await new Promise((resolve) => server.listen(0, '0.0.0.0', resolve))
  t.after(() => server.close())
  return server.address().port
}

test('수집한 지표를 줄여 cluster·node·app_id 라벨과 함께 EC2 Prometheus로 보낸다',
  { skip: !dockerReady && 'Docker가 없어 건너뜁니다', timeout: 180_000 }, async (t) => {
    const nodePort = await serve(t, { '/metrics/cadvisor': cadvisor, '/metrics': kubelet })
    const ksmPort = await serve(t, { '/metrics': ksm })

    // 운영과 다른 곳만 바꿉니다: 노드 목록 대신 같은 메타 라벨의 static_configs, HTTPS·토큰 대신 HTTP, 짧은 간격, 가짜 수신 주소.
    const nodeTarget = [
      'static_configs:',
      `  - targets: ['host.docker.internal:${nodePort}']`,
      '    labels:',
      `      __meta_kubernetes_node_name: ${node}`,
      '      __meta_kubernetes_node_label_gscode_kr_zone: service',
    ].map((line) => '    ' + line).join('\n')
    const network = 'gscode-metrics-test-' + process.pid
    const testConfig = renderConfig(`http://${network}-receiver:9090`)
      .replaceAll(/    scheme: https\n    metrics_path: (\S+)\n    authorization:\n      credentials_file: \S+\n    tls_config:\n      ca_file: \S+\n    kubernetes_sd_configs:\n      - role: node\n/g,
        (_, metricsPath) => `    metrics_path: ${metricsPath}\n${nodeTarget}\n`)
      .replace('kube-state-metrics.monitoring.svc:8080', `host.docker.internal:${ksmPort}`)
      .replace('scrape_interval: 30s', 'scrape_interval: 2s')
      .replace('scrape_timeout: 10s', 'scrape_timeout: 2s')
      .replace('batch_send_deadline: 30s', 'batch_send_deadline: 1s')
    assert.equal((testConfig.match(/host\.docker\.internal/g) || []).length, 3, testConfig)
    assert.doesNotMatch(testConfig, /kubernetes_sd_configs|credentials_file/)

    const work = await mkdtemp(path.join(os.tmpdir(), 'gscode-metrics-agent-'))
    t.after(() => rm(work, { recursive: true, force: true }))
    await writeFile(path.join(work, 'prometheus.yml'), testConfig)
    await writeFile(path.join(work, 'password'), 'push-secret')

    run(docker, ['network', 'create', network])
    t.after(() => spawnSync(docker, ['network', 'rm', network], { stdio: 'ignore', windowsHide: true }))
    // EC2와 같은 이미지·같은 수신 옵션입니다(compose.yaml.j2의 --web.enable-remote-write-receiver).
    run(docker, ['run', '-d', '--name', network + '-receiver', '--network', network, '-p', '127.0.0.1::9090', receiverImage,
      '--config.file=/etc/prometheus/prometheus.yml', '--storage.tsdb.path=/prometheus', '--web.enable-remote-write-receiver'])
    t.after(() => spawnSync(docker, ['rm', '-f', network + '-receiver'], { stdio: 'ignore', windowsHide: true }))
    run(docker, ['run', '-d', '--name', network + '-agent', '--network', network, '--add-host', 'host.docker.internal:host-gateway',
      '-v', work + ':/etc/config:ro', agentImage, '--agent', '--config.file=/etc/config/prometheus.yml', '--storage.agent.path=/tmp/agent'])
    t.after(() => spawnSync(docker, ['rm', '-f', network + '-agent'], { stdio: 'ignore', windowsHide: true }))
    const receiverPort = run(docker, ['port', network + '-receiver', '9090']).trim().split('\n')[0].split(':').pop()

    const series = async () => {
      const url = `http://127.0.0.1:${receiverPort}/api/v1/series?match[]=` + encodeURIComponent('{cluster="gscode-eks"}')
      const res = await fetch(url).catch(() => null)
      return res?.ok ? (await res.json()).data : []
    }
    let got = []
    const deadline = Date.now() + 90_000
    while (Date.now() < deadline) {
      got = await series()
      if (got.some((s) => s.__name__ === 'kube_deployment_status_replicas_available') &&
        got.some((s) => s.__name__ === 'container_memory_working_set_bytes') &&
        got.some((s) => s.__name__ === 'kubelet_running_pods') &&
        got.some((s) => s.__name__ === 'prometheus_remote_storage_bytes_total')) break
      await delay(1000)
    }
    const logs = spawnSync(docker, ['logs', network + '-agent'], { encoding: 'utf8', windowsHide: true })
    const summary = JSON.stringify(got, null, 2) + '\n' + logs.stdout + logs.stderr
    const named = (name) => got.filter((s) => s.__name__ === name)
    const names = [...new Set(got.map((s) => s.__name__))].sort()

    // 보낸 지표 이름은 이것뿐입니다(container_fs_*, machine_*, kubelet 요청 지표 등은 버림).
    assert.deepEqual(names, [
      'container_cpu_usage_seconds_total', 'container_memory_working_set_bytes',
      'kube_deployment_spec_replicas', 'kube_deployment_status_replicas_available',
      'kube_node_info', 'kube_node_labels', 'kube_node_status_allocatable', 'kube_node_status_capacity', 'kube_node_status_condition',
      'kube_pod_container_resource_limits', 'kube_pod_container_resource_requests', 'kube_pod_container_status_restarts_total',
      'kube_pod_info', 'kube_pod_status_phase', 'kube_pod_status_ready',
      'kubelet_running_pods', 'kubelet_volume_stats_capacity_bytes', 'kubelet_volume_stats_used_bytes',
      'prometheus_agent_active_series', 'prometheus_remote_storage_bytes_total', 'prometheus_remote_storage_highest_timestamp_in_seconds',
      'prometheus_remote_storage_queue_highest_sent_timestamp_seconds', 'prometheus_remote_storage_samples_failed_total',
      'prometheus_remote_storage_samples_pending', 'prometheus_remote_storage_samples_total',
      'scrape_duration_seconds', 'scrape_samples_post_metric_relabeling', 'scrape_samples_scraped', 'scrape_series_added', 'up',
    ], summary)

    // cAdvisor: 컨테이너(app, auth)와 노드 전체(id="/")만 남고, 긴 라벨(id·name·image)은 지워집니다.
    const memory = named('container_memory_working_set_bytes')
    assert.equal(memory.length, 3, summary)
    assert.deepEqual(memory.find((s) => s.id === '/'), {
      __name__: 'container_memory_working_set_bytes', cluster: 'gscode-eks', id: '/', instance: node, job: 'kubernetes-cadvisor', node, zone: 'service',
    })
    assert.deepEqual(memory.find((s) => s.container === 'app'), {
      __name__: 'container_memory_working_set_bytes', app_id: '3', cluster: 'gscode-eks', container: 'app', instance: node,
      job: 'kubernetes-cadvisor', namespace: 'app-3', node, pod: 'oil-stock-3-r1-abcde', zone: 'service',
    })
    assert.deepEqual(memory.find((s) => s.container === 'auth'), {
      __name__: 'container_memory_working_set_bytes', cluster: 'gscode-eks', container: 'auth', instance: node,
      job: 'kubernetes-cadvisor', namespace: 'gscode', node, pod: 'auth-6d8f9c7b5-xyz12', zone: 'service',
    })
    assert.equal(named('container_cpu_usage_seconds_total').length, 3, summary)

    // kube-state-metrics: Ready 상태와 CPU·메모리 용량·예약(노드 pod 상한 포함)만, uid 없이, 사용자 앱에는 app_id가 붙습니다.
    assert.deepEqual(named('kube_node_status_condition').map((s) => s.condition + '/' + s.status).sort(), ['Ready/false', 'Ready/true'])
    assert.deepEqual(named('kube_node_status_capacity').map((s) => s.resource).sort(), ['cpu', 'memory'])
    assert.deepEqual(named('kube_node_status_allocatable').map((s) => s.resource).sort(), ['cpu', 'pods'])
    assert.deepEqual(named('kube_pod_container_resource_requests').map((s) => s.resource), ['cpu'])
    assert.deepEqual(named('kube_pod_container_resource_limits').map((s) => s.resource), ['memory'])
    assert.ok(got.every((s) => !('uid' in s) && !('__tmp_keep' in s)), summary)
    assert.deepEqual(named('kube_pod_status_phase').map((s) => s.app_id), ['3', '3'])
    // 노드 그룹별 pod 수: pod는 namespace·pod·node만, 노드 그룹은 Terraform 접미사를 뗀 nodegroup 라벨로 남습니다.
    assert.deepEqual(named('kube_pod_info'), [{
      __name__: 'kube_pod_info', app_id: '3', cluster: 'gscode-eks', instance: 'kube-state-metrics', job: 'kube-state-metrics',
      namespace: 'app-3', node, pod: 'oil-stock-3-r1-abcde',
    }], summary)
    assert.deepEqual(named('kube_node_labels'), [{
      __name__: 'kube_node_labels', cluster: 'gscode-eks', instance: 'kube-state-metrics', job: 'kube-state-metrics', node, nodegroup: 'service',
    }], summary)
    assert.deepEqual(named('kube_deployment_spec_replicas'), [{
      __name__: 'kube_deployment_spec_replicas', cluster: 'gscode-eks', deployment: 'auth', instance: 'kube-state-metrics',
      job: 'kube-state-metrics', namespace: 'gscode',
    }])

    // 수집기 자신의 전송량은 서버 주소(url) 없이 남습니다.
    assert.ok(named('prometheus_remote_storage_bytes_total').every((s) => !('url' in s) && s.job === 'metrics-agent'), summary)
    // 모든 대상을 읽었습니다.
    assert.deepEqual(named('up').map((s) => s.job).sort(), ['kube-state-metrics', 'kubernetes-cadvisor', 'kubernetes-kubelet', 'metrics-agent'])
  })
