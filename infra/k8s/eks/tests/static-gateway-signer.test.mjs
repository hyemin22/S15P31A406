import assert from 'node:assert/strict'
import { execFileSync, spawnSync } from 'node:child_process'
import { randomUUID } from 'node:crypto'
import { mkdtemp, mkdir, readFile, rm, writeFile } from 'node:fs/promises'
import http from 'node:http'
import os from 'node:os'
import path from 'node:path'
import { setTimeout as delay } from 'node:timers/promises'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

// 정적 앱 버킷을 정적 게이트웨이 역할로만 읽게 한 변경(ADR 0054, S15P31A406-561, 보안 점검 V4-EDGE-05)을 검증합니다.
// 공유 클러스터·AWS에는 접근하지 않습니다.
// - 운영 EKS 오버레이를 렌더링해 서명 사이드카·서비스 계정·Nginx의 S3 주소를 보고, 로컬 오버레이는 그대로 SeaweedFS를 읽는지 봅니다.
// - Terraform(static.tf)의 버킷 정책에 익명(Principal *) 허용이 없고, 정적 게이트웨이 역할만 읽는지 봅니다.
// - Docker가 있으면 렌더링한 사이드카·Nginx 설정을 한 네트워크 네임스페이스(pod처럼)에 띄웁니다. 서명을 확인하는 SeaweedFS(익명 읽기 없음)와
//   EKS Pod Identity 에이전트 흉내(토큰을 확인하고 자격 증명을 주는 서버)를 써서, 서명 요청만 읽히고 실패 때 내부 오류 문구가 새지 않는지 봅니다.
// - 정적 게이트웨이의 서버 캐시(/assets/는 S15P31A406-595, 그 밖의 확장자 있는 파일은 S15P31A406-611)·pod 수·노드 분산·사이드카 자원 한도를 렌더링 결과로 보고,
//   Docker가 있으면 두 번째 요청부터 캐시에서 나가는지(HIT), 정적 루트(버전)가 바뀌면 새로 받는지, HTML 문서·큰 파일은 저장하지 않는지,
//   사이드카가 멈춰도 캐시한 파일은 나가는지 봅니다.
const root = fileURLToPath(new URL('../../../../', import.meta.url))
const kubectl = process.env.KUBECTL_BINARY || 'kubectl'
const docker = process.env.DOCKER_BINARY || 'docker'
const nginxImage = 'public.ecr.aws/nginx/nginx-unprivileged:1.30.7-alpine'
// compose.yml의 로컬 SeaweedFS와 같은 이미지입니다.
const seaweedImage = 'chrislusf/seaweedfs:4.48'
const run = (binary, args) =>
  execFileSync(binary, args, { encoding: 'utf8', maxBuffer: 32 * 1024 * 1024, windowsHide: true, stdio: ['ignore', 'pipe', 'pipe'] })
    .replaceAll('\r\n', '\n')

const documents = (yaml) => yaml.split(/^---\s*$/m)
const find = (yaml, kind, name) => {
  const result = documents(yaml).find(
    (part) => part.includes('\nkind: ' + kind + '\n') && new RegExp('^  name: ' + name + '$', 'm').test(part),
  )
  assert.ok(result, kind + ' ' + name + ' 리소스가 필요합니다')
  return result
}
// kustomize가 쓰는 ConfigMap data의 블록 문자열(key: |)과 한 줄 값만 읽습니다. 임의 YAML 파서를 구현하지 않습니다.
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
  const match = document.match(new RegExp('^  ' + key + ': (.*)$', 'm'))
  assert.ok(match, key + ' 값이 필요합니다')
  return match[1].replace(/^(['"])(.*)\1$/, '$2')
}
// 렌더링한 Deployment에서 컨테이너 하나(- name: 앞뒤)를 잘라 냅니다. kustomize 출력은 키 순서가 정해져 있습니다.
const containers = (deployment) => {
  const section = deployment.split('\n      containers:\n')[1].split(/\n {6}[a-zA-Z]/)[0]
  return section.split(/^ {6}- /m).slice(1).map((part) => ({ name: part.match(/^ {8}name: (.+)$/m)?.[1], text: part }))
}
const listUnder = (text, key) => {
  const match = text.match(new RegExp('^( *)' + key + ':\\n((?:\\1 *- .*\\n?)+)', 'm'))
  assert.ok(match, key + ' 목록이 필요합니다')
  return match[2].split('\n').filter(Boolean).map((line) => line.trim().slice(2))
}

// HCL에서 머리(예: data "aws_iam_policy_document" "static_bucket")로 시작하는 블록의 본문을 괄호 짝으로 잘라 냅니다.
const hclBlock = (text, header, from = 0) => {
  const start = text.indexOf(header, from)
  if (start < 0) return null
  const open = text.indexOf('{', start + header.length)
  let depth = 0
  for (let i = open; i < text.length; i++) {
    if (text[i] === '{') depth++
    else if (text[i] === '}' && --depth === 0) return { body: text.slice(open + 1, i), end: i + 1 }
  }
  throw new Error(header + ' 블록이 닫히지 않았습니다')
}
const hclBlocks = (text, header) => {
  const result = []
  for (let found = hclBlock(text, header); found; found = hclBlock(text, header, found.end)) result.push(found.body)
  return result
}
const withoutComments = (text) => text.split('\n').filter((line) => !/^\s*#/.test(line)).join('\n')

const eks = run(kubectl, ['kustomize', path.join(root, 'infra/k8s/eks')])
const local = run(kubectl, ['kustomize', path.join(root, 'infra/k8s/local')])
const deployment = find(eks, 'Deployment', 'static-gateway')
const signer = containers(deployment).find((container) => container.name === 's3-signer')
const eksEnv = find(eks, 'ConfigMap', 'static-gateway-env')
const template = block(find(eks, 'ConfigMap', 'static-gateway-templates-[a-z0-9]+'), 'default.conf.template')

test('운영 EKS 정적 게이트웨이는 루프백의 서명 사이드카로 S3를 읽는다', () => {
  assert.ok(signer, '서명 사이드카(s3-signer)가 필요합니다')
  // 공식 이미지, 버전과 멀티 아키텍처 인덱스 다이제스트 고정(ADR 0054)
  assert.match(signer.text, /image: public\.ecr\.aws\/aws-observability\/aws-sigv4-proxy:1\.13\.1@sha256:[0-9a-f]{64}\n/)
  assert.deepEqual(listUnder(signer.text, 'args'), [
    '--port=127.0.0.1:8090', '--name=s3', '--region=$(S3_REGION)', '--host=$(S3_HOST)', '--strip=Connection',
  ])
  // pod 밖에서 서명을 빌려 쓰지 못하게 포트를 열지 않고, 인증서 확인을 끄거나 HTTP로 S3를 부르지 않습니다.
  assert.ok(!/containerPort|no-verify-ssl|upstream-url-scheme|role-arn/.test(signer.text))
  assert.match(signer.text, /runAsUser: 65532/)
  assert.match(signer.text, /readOnlyRootFilesystem: true/)
  assert.match(signer.text, /allowPrivilegeEscalation: false/)
  // 운영 측정(ST-03)에서 256Mi로 OOMKilled된 뒤 올린 값입니다(S15P31A406-595). GOMEMLIMIT은 한도보다 작아야 Go가 먼저 회수합니다.
  assert.match(signer.text, /limits:\n\s+cpu: 500m\n\s+memory: 512Mi\n/)
  assert.match(signer.text, /- name: GOMEMLIMIT\n\s+value: 400MiB\n/)
  // 사이드카의 S3 주소·리전은 Nginx와 같은 ConfigMap에서 받습니다.
  for (const key of ['S3_HOST', 'S3_REGION']) {
    assert.match(signer.text, new RegExp('- name: ' + key + '\\n\\s+valueFrom:\\n\\s+configMapKeyRef:\\n\\s+key: ' + key + '\\n\\s+name: static-gateway-env'))
  }
  assert.equal(scalar(eksEnv, 'S3_ORIGIN'), 'http://127.0.0.1:8090')
  assert.match(scalar(eksEnv, 'S3_REGION'), /^[a-z]{2}-[a-z]+-\d$/)
  // Pod Identity 자격 증명은 사이드카에만 넣고, kubectl 기본 컨테이너는 Nginx로 둡니다.
  assert.match(deployment, /eks\.amazonaws\.com\/skip-containers: nginx\n/)
  assert.match(deployment, /kubectl\.kubernetes\.io\/default-container: nginx\n/)
  assert.match(deployment, /^ {6}serviceAccountName: static-gateway$/m)
  assert.match(deployment, /^ {6}automountServiceAccountToken: false$/m)
  const account = find(eks, 'ServiceAccount', 'static-gateway')
  assert.match(account, /^automountServiceAccountToken: false$/m)
  assert.match(account, /namespace: gscode-gateway/)
  // Nginx는 Service·NetworkPolicy의 세 포트 그대로입니다.
  const nginx = containers(deployment).find((container) => container.name === 'nginx')
  assert.deepEqual([...nginx.text.matchAll(/containerPort: (\d+)/g)].map((match) => match[1]), ['8080', '8081', '8082'])
})

// Nginx 설정에서 location 하나(머리부터 같은 들여쓰기의 닫는 괄호까지)를 잘라 냅니다. 안쪽 if는 한 줄입니다.
const nginxLocation = (text, header) => {
  const start = text.indexOf('    ' + header + ' {\n')
  assert.ok(start >= 0, header + ' location이 필요합니다')
  return text.slice(start, text.indexOf('\n    }\n', start))
}

// 서버 캐시를 쓰는 location이 공통으로 가져야 하는 줄입니다. 두 location이 따로 놀지 않게 같은 줄인지 봅니다.
const cacheLines = (location) => location.split('\n').map((line) => line.trim())
  .filter((line) => /^(proxy_cache|proxy_no_cache|proxy_ignore_headers)\b/.test(line))

test('정적 게이트웨이는 HTML이 아닌 파일을 정적 루트를 넣은 키로 pod의 디스크에 캐시한다(S15P31A406-595·611)', () => {
  const cachePath = template.match(/^proxy_cache_path (\S+) (.+);$/m)
  assert.ok(cachePath, 'proxy_cache_path가 필요합니다')
  assert.equal(cachePath[1], '/var/cache/nginx/static-assets')
  assert.match(cachePath[2], /\bkeys_zone=static_assets:10m\b/)
  assert.match(cachePath[2], /\bmax_size=512m\b/)
  const assets = nginxLocation(template, 'location ^~ /assets/')
  // 산출물 digest가 들어간 정적 루트가 키라 다른 앱·다른 버전의 파일과 섞이지 않습니다.
  assert.match(assets, /^\s+proxy_cache static_assets;$/m)
  assert.match(assets, /^\s+proxy_cache_key \$static_root\$raw_path;$/m)
  assert.match(assets, /^\s+proxy_cache_valid 200 7d;$/m)
  assert.match(assets, /^\s+proxy_cache_lock on;$/m)
  // 경로 헤더가 없거나 위험한 경로면 캐시를 보기 전에 404입니다.
  assert.ok(assets.indexOf('if ($static_root = "") { return 404; }') < assets.indexOf('proxy_cache '))
  assert.ok(assets.indexOf('if ($unsafe_path) { return 404; }') < assets.indexOf('proxy_cache '))
  assert.match(assets, /^\s+proxy_ignore_headers Set-Cookie Cache-Control Expires /m)
  assert.match(assets, /add_header Cache-Control "public, max-age=31536000, immutable";/)
  assert.match(assets, /^\s+proxy_no_cache \$cache_skip_large;$/m)

  // /assets/ 밖의 확장자 있는 파일(앱 public/)도 같은 키·같은 설정으로 캐시합니다(S15P31A406-611). 브라우저는 이름이 버전마다 같아 매번 확인합니다.
  const files = nginxLocation(template, 'location ~ \\.[A-Za-z0-9]+$')
  assert.deepEqual(cacheLines(files), cacheLines(assets))
  assert.match(files, /add_header Cache-Control "no-cache";/)
  assert.ok(!/immutable/.test(files))
  assert.match(files, /add_header X-Cache-Status \$upstream_cache_status;/)
  assert.ok(files.indexOf('if ($static_root = "") { return 404; }') < files.indexOf('proxy_cache '))
  assert.ok(files.indexOf('if ($unsafe_path) { return 404; }') < files.indexOf('proxy_cache '))
  // HTML 문서는 확장자 location보다 먼저 잡아 서버에 캐시하지 않습니다(정규식 location은 적힌 순서로 고름).
  const html = nginxLocation(template, 'location ~* \\.html?$')
  assert.ok(template.indexOf('location ~* \\.html?$') < template.indexOf('location ~ \\.[A-Za-z0-9]+$'))
  assert.deepEqual(cacheLines(html), [])
  assert.match(html, /add_header Cache-Control "no-cache";/)
  // SPA 경로·index.html(location /, @spa)과 다른 포트는 서버에 캐시하지 않습니다.
  assert.equal([...template.matchAll(/^\s+proxy_cache /gm)].length, 2)

  // 큰 응답(Content-Length 50,000,000바이트 이상 또는 없음)은 저장하지 않습니다. nginx map의 정규식을 같은 값으로 따져 봅니다.
  const skip = template.match(/^map \$upstream_http_content_length \$cache_skip_large \{\n\s+default 1;\n\s+"~(.+)" 0;\n\}$/m)
  assert.ok(skip, 'cache_skip_large map이 필요합니다')
  const cacheable = (length) => new RegExp(skip[1]).test(length)
  for (const length of ['0', '1', '4194304', '9999999', '10000000', '49999999']) assert.ok(cacheable(length), length)
  for (const length of ['', '50000000', '99999999', '100000000', '5000000000', '-1', '1e9']) assert.ok(!cacheable(length), length)

  // 머리말 JS·CSS(해시 이름)는 브라우저에 오래, 나머지 머리말 파일은 매번 확인합니다.
  assert.match(nginxLocation(template, 'location ^~ /_gscode/shell/assets/'), /add_header Cache-Control "public, max-age=31536000, immutable";/)
  assert.match(nginxLocation(template, 'location ^~ /_gscode/shell/'), /add_header Cache-Control "no-cache";/)

  for (const [name, yaml] of [['eks', eks], ['local', local]]) {
    const rendered = find(yaml, 'Deployment', 'static-gateway')
    const nginx = containers(rendered).find((container) => container.name === 'nginx')
    assert.match(nginx.text, /- mountPath: \/var\/cache\/nginx\/static-assets\n\s+name: asset-cache$/m, name)
    assert.match(rendered, /- emptyDir:\n\s+sizeLimit: 1Gi\n\s+name: asset-cache\n/, name)
  }
})

test('운영 정적 게이트웨이는 pod 3개를 노드에 나눠 두고 한 번에 하나씩만 내린다(S15P31A406-595)', () => {
  assert.match(deployment, /^  replicas: 3$/m)
  assert.match(deployment, /topologySpreadConstraints:\n\s+- labelSelector:\n\s+matchLabels:\n\s+app\.kubernetes\.io\/name: static-gateway\n\s+maxSkew: 1\n\s+topologyKey: kubernetes\.io\/hostname\n\s+whenUnsatisfiable: ScheduleAnyway\n/)
  for (const yaml of [eks, local]) {
    const budget = find(yaml, 'PodDisruptionBudget', 'static-gateway')
    assert.match(budget, /namespace: gscode-gateway/)
    assert.match(budget, /^  maxUnavailable: 1$/m)
    assert.match(budget, /selector:\n\s+matchLabels:\n\s+app\.kubernetes\.io\/name: static-gateway\n/)
  }
  // 로컬(Docker Desktop 노드 1대)은 1개 그대로입니다.
  assert.match(find(local, 'Deployment', 'static-gateway'), /^  replicas: 1$/m)
})

test('로컬 오버레이는 사이드카 없이 SeaweedFS를 읽는다', () => {
  const localDeployment = find(local, 'Deployment', 'static-gateway')
  assert.deepEqual(containers(localDeployment).map((container) => container.name), ['nginx'])
  assert.ok(!/serviceAccountName|skip-containers/.test(localDeployment))
  assert.equal(scalar(find(local, 'ConfigMap', 'static-gateway-env-[a-z0-9]+'), 'S3_ORIGIN'), 'http://host.docker.internal:18333')
})

test('bootstrap.sh는 사이드카가 반영된 정적 게이트웨이에만 사이드카 주소를 넣는다', async (t) => {
  const script = await readFile(path.join(root, 'infra/k8s/eks/bootstrap.sh'), 'utf8')
  const patch = script.split('name: static-gateway-env')[1].split('- target:')[0]
  assert.match(patch, /- op: replace\n\s+path: \/data\/S3_ORIGIN\n\s+value: \$STATIC_S3_ORIGIN\n/)
  assert.match(patch, /- op: replace\n\s+path: \/data\/S3_HOST\n\s+value: \$STATIC_BUCKET_DOMAIN\n/)
  // master에 아직 S3_REGION 키가 없어도 동기화가 깨지지 않게 add입니다.
  assert.match(patch, /- op: add\n\s+path: \/data\/S3_REGION\n\s+value: \$REGION\n/)
  assert.match(script, /\. "\$DIR\/static-gateway-origin\.sh"/)
  assert.match(script, /STATIC_S3_ORIGIN=\$\(static_gateway_s3_origin "\$STATIC_GATEWAY_CONTAINERS" "\$STATIC_BUCKET_DOMAIN"\)/)

  const bash = spawnSync('bash', ['--version'], { stdio: 'ignore', windowsHide: true }).status === 0
  if (!bash) return t.skip('bash가 없어 주소 고르기 함수는 건너뜁니다')
  const helper = path.join(root, 'infra/k8s/eks/static-gateway-origin.sh').replaceAll('\\', '/')
  const origin = (containers) => run('bash', ['-c', '. "$1"; static_gateway_s3_origin "$2" "$3"', 'origin', helper, containers, 'bucket.s3.us-east-2.amazonaws.com']).trim()
  assert.equal(origin('s3-signer nginx'), scalar(eksEnv, 'S3_ORIGIN'), '사이드카가 있으면 사이드카로 읽습니다')
  assert.equal(origin(''), scalar(eksEnv, 'S3_ORIGIN'), '새 클러스터(Deployment 없음)는 처음부터 사이드카로 읽습니다')
  // master 반영 전에 다시 실행해도 정적 앱이 멈추지 않게 예전처럼 버킷을 직접 읽습니다.
  assert.equal(origin('nginx'), 'https://bucket.s3.us-east-2.amazonaws.com')
  assert.equal(origin('nginx s3-signer-old'), 'https://bucket.s3.us-east-2.amazonaws.com')
})

test('정적 버킷 정책은 익명 읽기 없이 정적 게이트웨이 역할만 허용한다', async () => {
  const tf = withoutComments(await readFile(path.join(root, 'infra/terraform/platform/static.tf'), 'utf8'))
  const policy = hclBlock(tf, 'data "aws_iam_policy_document" "static_bucket"').body
  const statements = hclBlocks(policy, 'statement')
  assert.ok(statements.length >= 2)
  for (const statement of statements) {
    const effect = statement.match(/effect\s*=\s*"(\w+)"/)?.[1] ?? 'Allow'
    const principals = hclBlocks(statement, 'principals').map((body) => body.match(/type\s*=\s*"([^"]+)"/)?.[1])
    if (effect === 'Allow') assert.ok(!principals.includes('*'), 'Allow 문장에 Principal *가 있으면 안 됩니다:\n' + statement)
  }
  const read = statements.find((statement) => /sid\s*=\s*"ReadByStaticGateway"/.test(statement))
  assert.ok(read, 'ReadByStaticGateway 문장이 필요합니다')
  assert.match(read, /actions\s*=\s*\["s3:GetObject"\]/)
  assert.match(hclBlock(read, 'principals').body, /type\s*=\s*"AWS"\s+identifiers\s*=\s*\[module\.static_gateway_pod_identity\.iam_role_arn\]/)
  assert.match(hclBlock(read, 'condition').body, /variable\s*=\s*"aws:SourceVpce"\s+values\s*=\s*\[aws_vpc_endpoint\.s3\.id\]/)
  // 퍼블릭 차단은 그대로 켜 둡니다.
  const block = hclBlock(tf, 'resource "aws_s3_bucket_public_access_block" "static"').body
  for (const key of ['block_public_acls', 'block_public_policy', 'ignore_public_acls', 'restrict_public_buckets']) {
    assert.match(block, new RegExp(key + '\\s*=\\s*true'))
  }

  // 역할은 정적 버킷 파일 읽기만 하고, 운영 오버레이의 서비스 계정에 연결됩니다.
  const role = hclBlock(tf, 'module "static_gateway_pod_identity"').body
  assert.match(role, /source\s*=\s*"terraform-aws-modules\/eks-pod-identity\/aws"/)
  assert.deepEqual([...role.matchAll(/actions\s*=\s*\[([^\]]*)\]/g)].map((match) => match[1].trim()), ['"s3:GetObject"'])
  assert.match(role, /resources\s*=\s*\["\$\{aws_s3_bucket\.static\.arn\}\/\*"\]/)
  assert.match(role, /variable\s*=\s*"aws:SourceVpce"/)
  assert.match(role, /namespace\s*=\s*"gscode-gateway"/)
  assert.match(role, /service_account\s*=\s*"static-gateway"/)
  assert.ok(!/attach_\w+_policy\s*=\s*true/.test(role.replace(/attach_custom_policy\s*=\s*true/, '')), '다른 관리형 정책을 붙이지 않습니다')
})

const dockerReady = spawnSync(docker, ['info'], { stdio: 'ignore', windowsHide: true }).status === 0

const request = (port, pathname, { method = 'GET', headers = {}, body } = {}) =>
  new Promise((resolve, reject) => {
    const outgoing = http.request({ host: '127.0.0.1', port, path: pathname, method, headers }, (response) => {
      const chunks = []
      response.on('data', (chunk) => chunks.push(chunk))
      response.on('end', () => {
        const raw = Buffer.concat(chunks)
        resolve({ status: response.statusCode, headers: response.headers, raw, body: raw.toString('utf8') })
      })
    })
    outgoing.on('error', reject)
    outgoing.end(body)
  })

test('서명 사이드카와 Nginx를 한 pod처럼 띄우면 서명 요청만 읽히고 실패 문구가 새지 않는다',
  { skip: !dockerReady && 'Docker가 없어 건너뜁니다', timeout: 180_000 }, async (t) => {
    const id = randomUUID().slice(0, 8)
    const name = (part) => 'gscode-static-signer-' + part + '-' + id
    const network = name('net')
    const bucket = 'gscode-static'
    const appRoot = '/fuel-price-3/sha256-' + 'a'.repeat(64)
    const token = 'pod-identity-token-' + id
    const work = await mkdtemp(path.join(os.tmpdir(), 'gscode-static-signer-'))
    const created = []
    t.after(async () => {
      for (const args of created) spawnSync(docker, args, { stdio: 'ignore', windowsHide: true })
      await rm(work, { recursive: true, force: true })
    })
    for (const dir of ['seaweed', 'templates', 'agent', 'token']) await mkdir(path.join(work, dir))
    // 정적 게이트웨이 역할 자리의 계정은 이 버킷 읽기만, 파일을 올릴 관리 계정은 따로 둡니다. 익명 읽기는 두지 않습니다(운영 버킷 정책과 같음).
    await writeFile(path.join(work, 'seaweed/s3.json'), JSON.stringify({ identities: [
      { name: 'uploader', credentials: [{ accessKey: 'UPLOADER' + id, secretKey: 'uploader-secret' }], actions: ['Admin', 'Read', 'Write', 'List'] },
      { name: 'static-gateway', credentials: [{ accessKey: 'GATEWAY' + id, secretKey: 'gateway-secret' }], actions: ['Read:' + bucket] },
    ] }))
    await writeFile(path.join(work, 'templates/default.conf.template'), template)
    // EKS Pod Identity 에이전트처럼 토큰(Authorization)을 확인하고 임시 자격 증명을 줍니다. pod 루프백에서만 받습니다.
    await writeFile(path.join(work, 'agent/default.conf'), [
      'server {',
      '    listen 127.0.0.1:8091;',
      '    location = /v1/credentials {',
      '        if ($http_authorization != "' + token + '") { return 401; }',
      '        default_type application/json;',
      "        return 200 '" + JSON.stringify({ AccessKeyId: 'GATEWAY' + id, SecretAccessKey: 'gateway-secret', Expiration: '2099-01-01T00:00:00Z' }) + "';",
      '    }',
      '}',
      '',
    ].join('\n'))
    await writeFile(path.join(work, 'token/eks-pod-identity-token'), token)
    await writeFile(path.join(work, 'token/wrong-token'), 'wrong')

    const seaweed = name('s3')
    const pod = name('nginx')
    const s3Host = seaweed + ':8333'
    run(docker, ['network', 'create', network])
    created.unshift(['network', 'rm', network])
    run(docker, ['run', '-d', '--name', seaweed, '--network', network,
      '--mount', 'type=bind,source=' + path.join(work, 'seaweed') + ',target=/config,readonly',
      seaweedImage, 'server', '-dir=/data', '-ip.bind=0.0.0.0', '-s3', '-s3.port=8333', '-s3.config=/config/s3.json'])
    created.unshift(['rm', '-f', seaweed])
    // pod의 네트워크를 Nginx 컨테이너가 갖고, 사이드카·에이전트 흉내가 그 네트워크 네임스페이스에 들어갑니다(같은 127.0.0.1).
    run(docker, ['run', '-d', '--name', pod, '--network', network, '-p', '127.0.0.1::8080',
      '-e', 'S3_ORIGIN=' + scalar(eksEnv, 'S3_ORIGIN'), '-e', 'S3_HOST=' + s3Host, '-e', 'S3_PATH_PREFIX=/' + bucket,
      '-e', 'RESOLVER=127.0.0.11', '-e', 'GSCODE_HOME_URL=https://gscode.localhost/', '-e', 'APP_SHELL_ORIGIN=http://127.0.0.1:9',
      '--mount', 'type=bind,source=' + path.join(work, 'templates') + ',target=/etc/nginx/templates,readonly',
      nginxImage])
    created.unshift(['rm', '-f', pod])
    run(docker, ['run', '-d', '--name', name('agent'), '--network', 'container:' + pod,
      '--mount', 'type=bind,source=' + path.join(work, 'agent') + ',target=/etc/nginx/conf.d,readonly', nginxImage])
    created.unshift(['rm', '-f', name('agent')])
    const image = signer.text.match(/image: (.+)/)[1]
    // 렌더링한 인자에 시험 값만 넣습니다. 시험용 SeaweedFS가 HTTP라서 업스트림 방식만 http로 바꿉니다(운영은 HTTPS·인증서 확인).
    const signerArgs = listUnder(signer.text, 'args')
      .map((arg) => arg.replace('$(S3_HOST)', s3Host).replace('$(S3_REGION)', scalar(eksEnv, 'S3_REGION')))
    const startSigner = (tokenFile) => {
      const container = name('signer')
      spawnSync(docker, ['rm', '-f', container], { stdio: 'ignore', windowsHide: true })
      run(docker, ['run', '-d', '--name', container, '--network', 'container:' + pod,
        '--user', '65532:65532', '--read-only', '--cap-drop', 'ALL', '--security-opt', 'no-new-privileges',
        '-e', 'AWS_CONTAINER_CREDENTIALS_FULL_URI=http://127.0.0.1:8091/v1/credentials',
        '-e', 'AWS_CONTAINER_AUTHORIZATION_TOKEN_FILE=/var/run/secrets/pods.eks.amazonaws.com/serviceaccount/' + tokenFile,
        '--mount', 'type=bind,source=' + path.join(work, 'token') + ',target=/var/run/secrets/pods.eks.amazonaws.com/serviceaccount,readonly',
        image, ...signerArgs, '--upstream-url-scheme=http'])
      return container
    }
    created.unshift(['rm', '-f', name('signer')])
    // 시험 파일은 같은 이미지의 프록시를 관리 계정으로 띄워 S3 API로 올립니다.
    const uploader = name('uploader')
    run(docker, ['run', '-d', '--name', uploader, '--network', network, '-p', '127.0.0.1::8080',
      '-e', 'AWS_ACCESS_KEY_ID=UPLOADER' + id, '-e', 'AWS_SECRET_ACCESS_KEY=uploader-secret',
      image, '--name=s3', '--region=' + scalar(eksEnv, 'S3_REGION'), '--host=' + s3Host, '--upstream-url-scheme=http'])
    created.unshift(['rm', '-f', uploader])
    const port = (container) => Number(run(docker, ['port', container, '8080/tcp']).trim().split('\n')[0].split(':').pop())

    let ready = false
    for (let attempt = 0; attempt < 60 && !ready; attempt++) {
      const list = spawnSync(docker, ['exec', seaweed, 'sh', '-c',
        'echo "s3.bucket.create -name ' + bucket + '" | weed shell -master=127.0.0.1:9333 >/dev/null 2>&1; echo s3.bucket.list | weed shell -master=127.0.0.1:9333'],
      { encoding: 'utf8', windowsHide: true })
      ready = list.status === 0 && list.stdout.includes(bucket)
      if (!ready) await delay(1000)
    }
    assert.ok(ready, 'SeaweedFS 시작 실패: ' + spawnSync(docker, ['logs', seaweed], { encoding: 'utf8' }).stderr)
    const files = {
      '/index.html': ['text/html', '<!doctype html><title>app</title>'],
      // 한글·공백 파일 이름은 인코딩된 경로 그대로 서명돼야 합니다(ADR 0015).
      '/assets/%ED%95%9C%EA%B8%80%20%ED%8C%8C%EC%9D%BC-1a2b.js': ['text/javascript', 'console.log("한글")'],
      '/logo.svg': ['image/svg+xml', '<svg xmlns="http://www.w3.org/2000/svg"/>'],
      '/about.html': ['text/html', '<!doctype html><title>about</title>'],
    }
    // 앱 public/에 둔 큰 파일 자리(S15P31A406-611). Go 서버가 Content-Length를 스스로 붙이는 크기(수 KB)보다 커야
    // 사이드카가 S3의 Content-Length를 넘기는지(큰 응답 제외 map이 읽음)까지 확인됩니다.
    const largePath = '/loadtest/large-1mb.bin'
    const largeBody = Buffer.alloc(1024 * 1024, 'gscode-611-')
    // 다음 버전(다른 정적 루트)의 같은 경로는 내용이 다릅니다.
    const nextRoot = '/fuel-price-3/sha256-' + 'c'.repeat(64)
    const nextBody = Buffer.alloc(1024 * 1024 + 7, 'next-release-')
    // 서버 캐시에 넣지 않는 크기(50,000,000바이트)입니다.
    const hugePath = '/loadtest/huge.bin'
    const hugeBody = Buffer.alloc(50_000_000, 'h')
    const uploadPort = port(uploader)
    const upload = async (prefix, file, type, body) => {
      let response
      for (let attempt = 0; attempt < 20 && response?.status !== 200; attempt++) {
        response = await request(uploadPort, '/' + bucket + prefix + file, { method: 'PUT', headers: { 'Content-Type': type }, body }).catch(() => null)
        if (response?.status !== 200) await delay(500)
      }
      assert.equal(response?.status, 200, file + ' 올리기 실패: ' + response?.body)
    }
    for (const [file, [type, body]] of Object.entries(files)) await upload(appRoot, file, type, body)
    await upload(appRoot, largePath, 'application/octet-stream', largeBody)
    await upload(nextRoot, largePath, 'application/octet-stream', nextBody)
    await upload(appRoot, hugePath, 'application/octet-stream', hugeBody)

    // 서명 없는 요청(지금까지 VPC 엔드포인트로 허용되던 익명 읽기)은 막힙니다.
    const anonymous = spawnSync(docker, ['exec', seaweed, 'wget', '-q', '-O', '-', 'http://127.0.0.1:8333/' + bucket + appRoot + '/index.html'],
      { encoding: 'utf8', windowsHide: true })
    assert.notEqual(anonymous.status, 0)
    assert.match(anonymous.stderr, /403/)

    startSigner('eks-pod-identity-token')
    const gateway = port(pod)
    const get = (pathname, headers = {}) => request(gateway, pathname, { headers: { 'X-GSCode-Static-Root': appRoot, ...headers } })
    ready = false
    for (let attempt = 0; attempt < 100 && !ready; attempt++) {
      ready = (await get('/').catch(() => null))?.status === 200
      if (!ready) await delay(200)
    }
    assert.ok(ready, '정적 게이트웨이 시작 실패: ' + run(docker, ['logs', name('signer')]) + run(docker, ['logs', pod]))

    await t.test('서명해 읽은 파일·SPA 경로·한글 파일 이름·HEAD·조건부 요청이 그대로 동작한다', async () => {
      for (const [pathname, file] of [['/', '/index.html'], ['/reports/2026', '/index.html'], ['/logo.svg', '/logo.svg'],
        ['/assets/%ED%95%9C%EA%B8%80%20%ED%8C%8C%EC%9D%BC-1a2b.js', '/assets/%ED%95%9C%EA%B8%80%20%ED%8C%8C%EC%9D%BC-1a2b.js']]) {
        const response = await get(pathname)
        assert.equal(response.status, 200, pathname)
        assert.equal(response.body, files[file][1], pathname)
        assert.equal(response.headers['content-type'], files[file][0], pathname)
        assert.ok(!Object.keys(response.headers).some((key) => key.startsWith('x-amz-')), 'S3 내부 헤더는 지웁니다')
      }
      assert.equal((await get('/assets/missing-1a2b.js')).status, 404)
      const head = await request(gateway, '/', { method: 'HEAD', headers: { 'X-GSCode-Static-Root': appRoot } })
      assert.equal(head.status, 200)
      const etag = (await get('/index.html')).headers.etag
      assert.ok(etag)
      assert.equal((await get('/index.html', { 'If-None-Match': etag })).status, 304)
      assert.equal((await get('/index.html', { Range: 'bytes=0-8' })).body, '<!doctype')
    })

    await t.test('/assets/ 파일은 두 번째 요청부터 사이드카를 거치지 않고 pod의 캐시에서 나간다(S15P31A406-595)', async () => {
      const asset = '/assets/%ED%95%9C%EA%B8%80%20%ED%8C%8C%EC%9D%BC-1a2b.js'
      const first = await get(asset)
      assert.equal(first.status, 200)
      // 앞의 하위 테스트가 이미 받았으면 처음부터 HIT입니다. 어느 쪽이든 저장된 뒤에는 HIT입니다.
      assert.match(first.headers['x-cache-status'], /^(MISS|HIT)$/)
      const second = await get(asset)
      assert.equal(second.status, 200)
      assert.equal(second.body, files[asset][1])
      assert.equal(second.headers['x-cache-status'], 'HIT')
      assert.equal(second.headers['cache-control'], 'public, max-age=31536000, immutable')
      assert.equal(second.headers['content-type'], files[asset][0])
      assert.ok(!Object.keys(second.headers).some((key) => key.startsWith('x-amz-') || key === 'set-cookie'))
      // 캐시한 파일로도 조건부 요청·Range·HEAD가 그대로입니다.
      assert.ok(second.headers.etag)
      assert.equal((await get(asset, { 'If-None-Match': second.headers.etag })).status, 304)
      const range = await get(asset, { Range: 'bytes=0-6' })
      assert.equal(range.status, 206)
      assert.equal(range.body, 'console')
      assert.equal((await request(gateway, asset, { method: 'HEAD', headers: { 'X-GSCode-Static-Root': appRoot } })).status, 200)
      // 같은 경로라도 정적 루트(다른 앱·다른 버전)가 다르면 같은 캐시를 쓰지 않습니다.
      const other = await request(gateway, asset, { headers: { 'X-GSCode-Static-Root': '/other-app-9/sha256-' + 'b'.repeat(64) } })
      assert.equal(other.status, 404)
      assert.equal(other.body, 'Not Found\n')
      // 경로 헤더가 없거나 형식이 틀리면 캐시한 파일도 주지 않습니다.
      assert.equal((await request(gateway, asset)).status, 404)
      assert.equal((await request(gateway, asset, { headers: { 'X-GSCode-Static-Root': appRoot + '/' } })).status, 404)
      // index.html은 서버에 캐시하지 않습니다.
      const index = await get('/')
      assert.equal(index.headers['x-cache-status'], undefined)
      assert.equal(index.headers['cache-control'], 'no-cache')
    })

    await t.test('/assets/ 밖의 파일도 정적 루트별로 캐시하고, HTML 문서와 큰 파일은 캐시하지 않는다(S15P31A406-611)', async () => {
      const first = await get(largePath)
      assert.equal(first.status, 200)
      assert.equal(first.headers['x-cache-status'], 'MISS')
      assert.ok(first.raw.equals(largeBody))
      // 사이드카가 S3의 Content-Length를 넘겨야 큰 응답 제외 map이 크기를 읽습니다(없으면 저장하지 않음).
      assert.equal(first.headers['content-length'], String(largeBody.length))
      const second = await get(largePath)
      assert.equal(second.status, 200)
      assert.equal(second.headers['x-cache-status'], 'HIT')
      assert.ok(second.raw.equals(largeBody))
      assert.equal(second.headers['content-type'], 'application/octet-stream')
      // 이름이 버전마다 같으므로 브라우저는 계속 매번 확인합니다. 확인(304)·Range·HEAD도 캐시에서 답합니다.
      assert.equal(second.headers['cache-control'], 'no-cache')
      assert.ok(!Object.keys(second.headers).some((key) => key.startsWith('x-amz-') || key === 'set-cookie'))
      assert.equal((await get(largePath, { 'If-None-Match': second.headers.etag })).status, 304)
      const range = await get(largePath, { Range: 'bytes=0-5' })
      assert.equal(range.status, 206)
      assert.equal(range.body, 'gscode')
      assert.equal((await request(gateway, largePath, { method: 'HEAD', headers: { 'X-GSCode-Static-Root': appRoot } })).status, 200)
      // 앞의 하위 테스트에서 받은 작은 파일도 저장돼 있습니다.
      assert.equal((await get('/logo.svg')).headers['x-cache-status'], 'HIT')

      // 새 버전(정적 루트가 다름)은 같은 경로라도 새로 받고, 이전 버전 키의 내용은 그대로입니다.
      const getNext = (pathname) => request(gateway, pathname, { headers: { 'X-GSCode-Static-Root': nextRoot } })
      const next = await getNext(largePath)
      assert.equal(next.status, 200)
      assert.equal(next.headers['x-cache-status'], 'MISS')
      assert.ok(next.raw.equals(nextBody))
      assert.equal((await getNext(largePath)).headers['x-cache-status'], 'HIT')
      const previous = await get(largePath)
      assert.equal(previous.headers['x-cache-status'], 'HIT')
      assert.ok(previous.raw.equals(largeBody))
      // 다른 버전에 없는 파일은 캐시와 상관없이 404입니다.
      assert.equal((await getNext('/logo.svg')).status, 404)

      // HTML 문서(SPA 경로, index.html, 다른 .html)는 서버에 저장하지 않습니다.
      for (const pathname of ['/', '/reports/2026', '/index.html', '/about.html']) {
        for (let i = 0; i < 2; i++) {
          const response = await get(pathname)
          assert.equal(response.status, 200, pathname)
          assert.equal(response.headers['x-cache-status'], undefined, pathname)
          assert.equal(response.headers['cache-control'], 'no-cache', pathname)
        }
      }

      // 큰 응답은 저장하지 않고 매번 사이드카로 읽습니다.
      for (let i = 0; i < 2; i++) {
        const huge = await get(hugePath)
        assert.equal(huge.status, 200)
        assert.equal(huge.raw.length, hugeBody.length)
        assert.equal(huge.headers['x-cache-status'], 'MISS')
      }
    })

    await t.test('사이드카는 pod 밖에서 닿지 않는다(서명을 빌려 쓸 수 없음)', () => {
      const outside = spawnSync(docker, ['exec', seaweed, 'wget', '-T', '3', '-q', '-O', '-', 'http://' + pod + ':8090/' + bucket + appRoot + '/index.html'],
        { encoding: 'utf8', windowsHide: true })
      assert.notEqual(outside.status, 0)
      assert.match(outside.stderr, /refused|timed out/i)
    })

    await t.test('자격 증명을 받지 못하면 내부 오류 문구 대신 502를 준다', async () => {
      startSigner('wrong-token')
      let response
      for (let attempt = 0; attempt < 50 && response?.status !== 502; attempt++) {
        response = await get('/').catch(() => null)
        if (response?.status !== 502) await delay(200)
      }
      // 아직 캐시하지 않은 파일만 봅니다(앞에서 받은 /logo.svg 등은 캐시에서 나감).
      for (const pathname of ['/', '/reports/2026', '/about.html', '/never-fetched.svg', '/assets/app-1a2b.js']) {
        const failed = await get(pathname)
        assert.equal(failed.status, 502, pathname)
        assert.equal(failed.body, 'Bad Gateway\n', pathname)
        assert.equal(failed.headers['cache-control'], 'no-store', pathname)
      }
      const logs = spawnSync(docker, ['logs', name('signer')], { encoding: 'utf8', windowsHide: true })
      assert.match(logs.stdout + logs.stderr, /NoCredentialProviders/, '사이드카 로그에는 원인이 남아야 합니다')
    })

    await t.test('사이드카가 멈추면 502를 준다. 캐시한 파일(/assets/와 그 밖)은 그대로 나간다', async () => {
      run(docker, ['rm', '-f', name('signer')])
      for (const pathname of ['/', '/about.html', hugePath]) {
        const failed = await get(pathname)
        assert.equal(failed.status, 502, pathname)
        assert.equal(failed.body, 'Bad Gateway\n', pathname)
      }
      for (const pathname of ['/assets/%ED%95%9C%EA%B8%80%20%ED%8C%8C%EC%9D%BC-1a2b.js', '/logo.svg', largePath]) {
        const cached = await get(pathname)
        assert.equal(cached.status, 200, pathname)
        assert.equal(cached.headers['x-cache-status'], 'HIT', pathname)
      }
    })
  })
