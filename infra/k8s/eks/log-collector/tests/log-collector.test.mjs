import assert from 'node:assert/strict'
import { execFileSync, spawnSync } from 'node:child_process'
import { mkdtempSync, rmSync } from 'node:fs'
import { mkdtemp, mkdir, rm, writeFile } from 'node:fs/promises'
import http from 'node:http'
import os from 'node:os'
import path from 'node:path'
import { setTimeout as delay } from 'node:timers/promises'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

// 운영 EKS 로그 수집기(ADR 0030)를 검증합니다. 공유 클러스터·Loki에는 접근하지 않습니다.
// - 차트(fluent/fluent-bit)를 values.yaml로 렌더링해 DaemonSet·RBAC·설정을 확인하고, kustomize(Namespace·ExternalSecret)를 확인합니다.
// - Docker가 있으면 렌더링한 설정 그대로 Fluent Bit 컨테이너를 띄워, 노드 로그 모양의 파일을 가짜 Loki로 보내 라벨·메타데이터·소음 제거를 봅니다.
//   kubernetes 필터는 API 서버 대신 미리 넣은 pod 정보(Kube_Meta_Preload_Cache_Dir)를 읽고, 전송은 TLS 없이 가짜 Loki로 바꿉니다.
const dir = fileURLToPath(new URL('../', import.meta.url))
const helm = process.env.HELM_BINARY || 'helm'
const kubectl = process.env.KUBECTL_BINARY || 'kubectl'
const docker = process.env.DOCKER_BINARY || 'docker'
// bootstrap.sh의 FLUENT_BIT_CHART_VERSION, values.yaml의 image.tag와 같습니다.
const chartVersion = '0.58.3'
const image = 'cr.fluentbit.io/fluent/fluent-bit:5.1.3'
const run = (binary, args, env = process.env) => execFileSync(binary, args, {
  env, encoding: 'utf8', windowsHide: true, maxBuffer: 16 * 1024 * 1024, stdio: ['ignore', 'pipe', 'pipe'],
}).replaceAll('\r\n', '\n')

const documents = (yaml) => yaml.split(/^---\s*$/m)
const find = (yaml, kind, name) => documents(yaml).find((part) => part.includes('\nkind: ' + kind + '\n') &&
  new RegExp('^  name: ' + name + '$', 'm').test(part))
// ConfigMap data의 블록 문자열(key: |)과 따옴표 문자열(key: "...")을 읽습니다.
const configData = (part, key) => {
  const block = part.match(new RegExp('^  ' + key.replace('.', '\\.') + ': \\|-?\\n((?:    .*\\n|\\n)*)', 'm'))
  if (block) return block[1].split('\n').map((line) => line.slice(4)).join('\n')
  const quoted = part.match(new RegExp('^  ' + key.replace('.', '\\.') + ': (".*")$', 'm'))
  return quoted && JSON.parse(quoted[1])
}

// 각자의 helm repo 설정과 섞이지 않게 빈 저장소 설정·캐시로 차트를 받습니다.
const helmHome = mkdtempSync(path.join(os.tmpdir(), 'gscode-helm-'))
process.on('exit', () => rmSync(helmHome, { recursive: true, force: true }))
const helmEnv = { ...process.env, HELM_REPOSITORY_CONFIG: path.join(helmHome, 'repositories.yaml'),
  HELM_REPOSITORY_CACHE: path.join(helmHome, 'cache'), HELM_CACHE_HOME: path.join(helmHome, 'cache') }
const rendered = run(helm, ['template', 'fluent-bit', 'fluent-bit', '--repo', 'https://fluent.github.io/helm-charts',
  '--version', chartVersion, '--namespace', 'logging', '-f', path.join(dir, 'values.yaml')], helmEnv)
const config = configData(find(rendered, 'ConfigMap', 'fluent-bit'), 'fluent-bit.conf')
const lua = configData(find(rendered, 'ConfigMap', 'fluent-bit-luascripts'), 'gscode.lua')
const parsers = configData(find(rendered, 'ConfigMap', 'fluent-bit'), 'custom_parsers.conf')

test('DaemonSet은 모든 노드에 고정한 이미지로 뜨고, 노드 로그를 읽기 전용으로·상태를 노드에 두며 Secret에서 전송 값을 읽는다', () => {
  const daemonSet = find(rendered, 'DaemonSet', 'fluent-bit')
  assert.ok(daemonSet)
  assert.match(daemonSet, /image: "cr\.fluentbit\.io\/fluent\/fluent-bit:5\.1\.3"/)
  assert.match(daemonSet, /tolerations:\n\s+- operator: Exists/)
  assert.match(daemonSet, /priorityClassName: system-node-critical/)
  assert.match(daemonSet, /requests:\n\s+cpu: 50m\n\s+memory: 64Mi/)
  assert.match(daemonSet, /limits:\n\s+memory: 128Mi/)
  assert.match(daemonSet, /- mountPath: \/var\/log\n\s+name: varlog\n\s+readOnly: true/)
  assert.match(daemonSet, /path: \/var\/fluent-bit\/state\n\s+type: DirectoryOrCreate/)
  assert.match(daemonSet, /envFrom:\n\s+- secretRef:\n\s+name: loki-push/)
  assert.match(daemonSet, /readOnlyRootFilesystem: true/)
  // 차트 테스트 pod(busybox:latest)는 만들지 않습니다.
  assert.doesNotMatch(rendered, /busybox/)
  // pod 정보를 읽는 권한만 있습니다.
  assert.match(find(rendered, 'ClusterRole', 'fluent-bit'), /resources:\n\s+- namespaces\n\s+- pods\n\s+verbs:\n\s+- get\n\s+- list\n\s+- watch/)
})

test('설정은 HTTPS·전송 계정으로 Loki에 보내고, 라벨·메타데이터 키를 정하며, 버퍼를 노드 디스크에 둔다', () => {
  assert.match(config, /Name loki\n\s+Match kube\.\*\n\s+Host \$\{LOKI_HOST\}\n\s+Port 3100\n\s+URI \/loki\/api\/v1\/push\n\s+tls On\n\s+tls\.verify On/)
  assert.match(config, /http_user gscode-log-collector\n\s+http_passwd \$\{LOKI_PASSWORD\}/)
  assert.match(config, /label_keys \$app_id,\$source,\$namespace,\$app,\$level/)
  assert.match(config, /structured_metadata pod=\$pod,container=\$container,node=\$node,image_digest=\$image_digest/)
  assert.match(config, /Retry_Limit no_limits\n\s+storage\.total_limit_size 1G/)
  assert.match(config, /DB \/var\/fluent-bit\/state\/tail\.db/)
  assert.match(config, /storage\.path \/var\/fluent-bit\/state\/storage/)
  assert.match(config, /Exclude_Path \/var\/log\/containers\/\*_logging_\*\.log/)
  // 비밀값은 설정에 없고 환경 변수로만 들어옵니다.
  assert.doesNotMatch(rendered, /gscode\.co\.kr|ssafy\.io/)
})

test('kustomize는 logging Namespace와 Parameter Store에서 전송 값을 읽는 ExternalSecret을 만든다', () => {
  const yaml = run(kubectl, ['kustomize', dir])
  assert.ok(find(yaml, 'Namespace', 'logging'))
  const secret = find(yaml, 'ExternalSecret', 'loki-push')
  assert.ok(secret)
  assert.match(secret, /namespace: logging/)
  assert.match(secret, /kind: ClusterSecretStore\n\s+name: gscode-parameter-store/)
  assert.match(secret, /key: \/gscode\/prod\/ops\/loki-url/)
  assert.match(secret, /key: \/gscode\/prod\/monitoring\/loki-push-password/)
  // 서버 주소(https://<도메인>:3100)에서 호스트만 꺼냅니다.
  assert.match(secret.replace(/\s+/g, ' '), /LOKI_HOST: '\{\{ \.url \| trimPrefix "https:\/\/" \| splitList ":" \| first \| trimSuffix "\/" \}\}'/)
  // values.yaml은 kustomize 리소스가 아닙니다.
  assert.doesNotMatch(yaml, /luaScripts/)
})

const dockerReady = spawnSync(docker, ['info'], { stdio: 'ignore', windowsHide: true }).status === 0

test('Fluent Bit 설정 문법이 맞다(--dry-run)', { skip: !dockerReady && 'Docker가 없어 건너뜁니다' }, async (t) => {
  const work = await mkdtemp(path.join(os.tmpdir(), 'gscode-fluent-bit-'))
  t.after(() => rm(work, { recursive: true, force: true }))
  await mkdir(path.join(work, 'conf'))
  await mkdir(path.join(work, 'scripts'))
  await writeFile(path.join(work, 'conf', 'fluent-bit.conf'), config)
  await writeFile(path.join(work, 'conf', 'custom_parsers.conf'), parsers)
  await writeFile(path.join(work, 'scripts', 'gscode.lua'), lua)
  const result = spawnSync(docker, ['run', '--rm', '-e', 'LOKI_HOST=loki.example.invalid', '-e', 'LOKI_PASSWORD=x',
    '-v', path.join(work, 'conf') + ':/fluent-bit/etc/conf:ro', '-v', path.join(work, 'scripts') + ':/fluent-bit/scripts:ro',
    image, '--dry-run', '--config=/fluent-bit/etc/conf/fluent-bit.conf'], { encoding: 'utf8', windowsHide: true })
  assert.equal(result.status, 0, result.stdout + result.stderr)
  assert.match(result.stdout + result.stderr, /configuration test is successful/)
})

// 노드의 /var/log/containers/<pod>_<네임스페이스>_<컨테이너>-<ID>.log와 같은 이름·CRI 형식의 파일입니다.
const containerId = 'c'.repeat(64)
const appDigest = 'sha256:' + 'a'.repeat(64)
const platformDigest = 'sha256:' + 'b'.repeat(64)
const now = new Date().toISOString().replace('Z', '000000Z')
const cri = (...lines) => lines.map((line) => now + ' stdout F ' + line + '\n').join('')
const pods = [
  {
    namespace: 'app-3', pod: 'oil-stock-3-r0123456789-abcde', container: 'app',
    labels: { 'app.kubernetes.io/name': 'oil-stock-3', 'gscode.co.kr/release': '3-abc' },
    image: '123456789012.dkr.ecr.ap-northeast-2.amazonaws.com/apps/oil-stock-3@' + appDigest,
    lines: cri(
      JSON.stringify({ '@timestamp': '2026-10-27T12:00:00.000+09:00', level: 'ERROR', message: 'DB 연결 실패', stack_trace: 'java.sql.SQLException' }),
      JSON.stringify({ level: 'ERROR', message: 'TypeError: data is undefined', source: 'FE' }),
      JSON.stringify({ level: 'INFO', message: 'GET /actuator/health 200' }),
      '2026-10-27T12:00:01.000+09:00  WARN 1 --- [oil-stock] [main] o.s.b.Foo : 느린 질의',
    ),
  },
  {
    namespace: 'gscode', pod: 'auth-6d8f9c7b5-xyz12', container: 'auth',
    labels: { 'app.kubernetes.io/name': 'auth' },
    image: '123456789012.dkr.ecr.ap-northeast-2.amazonaws.com/gscode/auth:6c10a8af',
    imageID: '123456789012.dkr.ecr.ap-northeast-2.amazonaws.com/gscode/auth@' + platformDigest,
    lines: cri(
      '2026-10-27T12:00:00.000+09:00 ERROR 1 --- [auth] [nio-8082-exec-1] k.c.g.a.Foo : 로그인 처리 실패',
      'java.lang.IllegalStateException: boom',
      '\tat kr.co.gscode.auth.Foo.bar(Foo.kt:10)',
      '2026-10-27T12:00:02.000+09:00  INFO 1 --- [auth] [main] k.c.g.a.Foo : 시작함',
    ),
  },
  {
    namespace: 'kube-system', pod: 'coredns-5d78c9869d-abcde', container: 'coredns',
    labels: { 'k8s-app': 'kube-dns' },
    image: 'coredns:v1.11.1',
    lines: cri('[INFO] plugin/reload: Running configuration', '[ERROR] plugin/errors: 2 example. A: read udp timeout'),
  },
]

const podMeta = (p) => JSON.stringify({
  apiVersion: 'v1', kind: 'Pod',
  metadata: { name: p.pod, namespace: p.namespace, labels: p.labels, uid: '00000000-0000-0000-0000-000000000000' },
  spec: { nodeName: 'ip-10-0-1-23.ap-northeast-2.compute.internal', containers: [{ name: p.container, image: p.image }] },
  // containerd는 컨테이너 상태의 image에 이미지 설정 ID(sha256:...)를, imageID에 <저장소>@<매니페스트 digest>를 넣습니다(운영 EKS에서 확인).
  status: {
    containerStatuses: [{
      name: p.container, image: 'sha256:' + 'f'.repeat(64), imageID: p.imageID ?? (p.image.includes('@') ? p.image : ''),
      containerID: 'containerd://' + containerId,
    }],
  },
})

test('노드 로그를 라벨·구조화 메타데이터와 함께 Loki로 보내고 헬스체크·시스템 정보 로그는 버린다',
  { skip: !dockerReady && 'Docker가 없어 건너뜁니다', timeout: 120_000 }, async (t) => {
    const pushes = []
    const server = http.createServer((req, res) => {
      let body = ''
      req.on('data', (chunk) => { body += chunk })
      req.on('end', () => {
        pushes.push({ url: req.url, auth: req.headers.authorization, body: JSON.parse(body) })
        res.writeHead(204).end()
      })
    })
    await new Promise((resolve) => server.listen(0, '0.0.0.0', resolve))
    t.after(() => server.close())

    const work = await mkdtemp(path.join(os.tmpdir(), 'gscode-fluent-bit-'))
    t.after(() => rm(work, { recursive: true, force: true }))
    for (const sub of ['conf', 'scripts', 'containers', 'meta', 'state']) await mkdir(path.join(work, sub))
    // 운영과 다른 곳만 바꿉니다: TLS를 끈 가짜 Loki, API 서버 대신 미리 넣은 pod 정보.
    const testConfig = config
      .replace('Port 3100', 'Port ' + server.address().port)
      .replace('tls On', 'tls Off')
      .replace('tls.verify On', 'tls.verify Off')
      .replace('Buffer_Size 0', 'Buffer_Size 0\n    Kube_Meta_Preload_Cache_Dir /meta\n    Kube_URL http://127.0.0.1:9')
      .replace('Flush 1', 'Flush 1\n    Grace 1')
    assert.notEqual(testConfig, config)
    await writeFile(path.join(work, 'conf', 'fluent-bit.conf'), testConfig)
    await writeFile(path.join(work, 'conf', 'custom_parsers.conf'), parsers)
    await writeFile(path.join(work, 'scripts', 'gscode.lua'), lua)
    for (const p of pods) {
      await writeFile(path.join(work, 'meta', p.namespace + '_' + p.pod + '.meta'), podMeta(p))
    }

    const name = 'gscode-fluent-bit-test-' + process.pid
    run(docker, ['run', '-d', '--name', name, '--add-host', 'host.docker.internal:host-gateway',
      '-e', 'LOKI_HOST=host.docker.internal', '-e', 'LOKI_PASSWORD=push-secret',
      '-v', path.join(work, 'conf') + ':/fluent-bit/etc/conf:ro', '-v', path.join(work, 'scripts') + ':/fluent-bit/scripts:ro',
      '-v', path.join(work, 'containers') + ':/var/log/containers', '-v', path.join(work, 'meta') + ':/meta:ro',
      '-v', path.join(work, 'state') + ':/var/fluent-bit/state', image, '--config=/fluent-bit/etc/conf/fluent-bit.conf'])
    t.after(() => spawnSync(docker, ['rm', '-f', name], { stdio: 'ignore', windowsHide: true }))
    // 처음 뜰 때 이미 있는 파일은 끝에서부터 읽으므로, 뜬 뒤에 파일을 만듭니다.
    await delay(3000)
    for (const p of pods) {
      await writeFile(path.join(work, 'containers', `${p.pod}_${p.namespace}_${p.container}-${containerId}.log`), p.lines)
    }

    const entries = () => pushes.flatMap((push) => push.body.streams.flatMap((s) => s.values.map((v) => ({ labels: s.stream, line: v[1], meta: v[2] ?? {} }))))
    const deadline = Date.now() + 60_000
    while (entries().length < 6 && Date.now() < deadline) await delay(500)
    const logs = spawnSync(docker, ['logs', name], { encoding: 'utf8', windowsHide: true })
    const got = entries()
    const summary = JSON.stringify(got, null, 2) + '\n' + logs.stdout + logs.stderr

    assert.equal(pushes[0]?.url, '/loki/api/v1/push', summary)
    assert.equal(pushes[0].auth, 'Basic ' + Buffer.from('gscode-log-collector:push-secret').toString('base64'))

    const byLine = (text) => got.find((e) => e.line.includes(text))
    // 사용자 앱: app_id·source·level 라벨, 환경은 이미지 digest 메타데이터로 고릅니다.
    const beError = byLine('DB 연결 실패')
    assert.deepEqual(beError?.labels, { job: 'eks', app_id: '3', source: 'BE', level: 'error' }, summary)
    assert.equal(beError.meta.image_digest, appDigest)
    assert.equal(beError.meta.pod, 'oil-stock-3-r0123456789-abcde')
    assert.equal(beError.meta.container, 'app')
    assert.equal(beError.meta.node, 'ip-10-0-1-23.ap-northeast-2.compute.internal')
    // 원문 JSON 한 줄이 그대로 로그 줄입니다.
    assert.equal(JSON.parse(beError.line).stack_trace, 'java.sql.SQLException')
    assert.deepEqual(byLine('TypeError')?.labels, { job: 'eks', app_id: '3', source: 'FE', level: 'error' }, summary)
    assert.deepEqual(byLine('느린 질의')?.labels, { job: 'eks', app_id: '3', source: 'BE', level: 'warn' }, summary)
    assert.equal(byLine('/actuator/health'), undefined, summary)

    // 플랫폼 앱: namespace·app·level 라벨, 기본 텍스트 형식의 예외 스택은 한 줄로 묶입니다.
    const authError = byLine('로그인 처리 실패')
    assert.deepEqual(authError?.labels, { job: 'eks', namespace: 'gscode', app: 'auth', level: 'error' }, summary)
    assert.match(authError.line, /IllegalStateException: boom\n\tat kr\.co\.gscode\.auth\.Foo\.bar/)
    assert.deepEqual(byLine('시작함')?.labels, { job: 'eks', namespace: 'gscode', app: 'auth', level: 'info' }, summary)
    // 태그로 띄운 플랫폼 앱도 imageID의 매니페스트 digest를 씁니다. 이미지 설정 ID(f…)는 쓰지 않습니다.
    assert.equal(byLine('시작함').meta.image_digest, platformDigest)

    // 시스템 네임스페이스: 오류·경고만 보냅니다.
    assert.deepEqual(byLine('read udp timeout')?.labels, { job: 'eks', namespace: 'kube-system', app: 'kube-dns', level: 'error' }, summary)
    assert.equal(byLine('Running configuration'), undefined, summary)
    assert.equal(got.length, 6, summary)
  })
