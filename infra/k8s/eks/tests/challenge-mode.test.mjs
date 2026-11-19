import assert from 'node:assert/strict'
import { execFileSync, spawnSync } from 'node:child_process'
import { appendFile, cp, mkdtemp, readFile, rm } from 'node:fs/promises'
import { existsSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

// 챌린지 5,000명 측정 구성(S15P31A406-603)의 켜고 끄는 장치를 검증합니다. 공유 클러스터·AWS에는 접근하지 않습니다.
// - Kustomize Component(infra/k8s/eks/challenge)를 Argo CD처럼 운영 오버레이에 붙이면 Envoy 프록시만 3개가 되는지 봅니다.
// - challenge-mode.sh가 가짜 kubectl로 어떤 patch를 보내는지, 그 patch가 bootstrap.sh의 Application에 맞는지 봅니다.
// - Terraform 변수가 평상시 값을 그대로 두고 challenge_mode로만 바뀌는지 파일 값으로 봅니다(terraform validate는 MR 검사에서 따로 돌림).
const root = fileURLToPath(new URL('../../../../', import.meta.url))
const eks = path.join(root, 'infra/k8s/eks')
const kubectl = process.env.KUBECTL_BINARY || 'kubectl'
const read = (relative) => readFile(path.join(root, relative), 'utf8').then((text) => text.replaceAll('\r\n', '\n'))
const run = (binary, args, options = {}) =>
  execFileSync(binary, args, { encoding: 'utf8', maxBuffer: 32 * 1024 * 1024, windowsHide: true, stdio: ['ignore', 'pipe', 'pipe'], ...options })
    .replaceAll('\r\n', '\n')
const documents = (yaml) => yaml.split(/^---\s*$/m)
const envoyReplicas = (yaml) => {
  const proxy = documents(yaml).find((part) => part.includes('\nkind: EnvoyProxy\n'))
  assert.ok(proxy, 'EnvoyProxy가 필요합니다')
  return Number(proxy.match(/envoyDeployment:\n(?:\s+.*\n)*?\s+replicas: (\d+)/)[1])
}

// Argo CD는 spec.source.kustomize.components를 kustomization.yaml의 components에 더한 뒤 렌더링합니다. 임시 복사본에서 같은 일을 합니다.
const renderOverlay = async (components) => {
  const dir = await mkdtemp(path.join(os.tmpdir(), 'challenge-'))
  try {
    await cp(path.join(root, 'infra/k8s'), path.join(dir, 'k8s'), { recursive: true })
    if (components.length) {
      await appendFile(path.join(dir, 'k8s/eks/kustomization.yaml'), '\ncomponents:\n' + components.map((c) => '  - ' + c + '\n').join(''))
    }
    return run(kubectl, ['kustomize', path.join(dir, 'k8s/eks')])
  } finally {
    await rm(dir, { recursive: true, force: true })
  }
}

test('Component challenge를 붙이면 Envoy 프록시만 2개에서 3개가 되고 나머지 리소스는 같다', async () => {
  const normal = await renderOverlay([])
  const challenge = await renderOverlay(['challenge'])
  assert.equal(envoyReplicas(normal), 2)
  assert.equal(envoyReplicas(challenge), 3)
  const strip = (yaml) => yaml.replace(/(envoyDeployment:\n(?:\s+.*\n)*?\s+replicas: )\d+/, '$1N')
  assert.equal(strip(challenge), strip(normal))
})

test('Component는 운영 오버레이 resources에 들어 있지 않아 평상시에는 적용되지 않는다', async () => {
  const kustomization = await read('infra/k8s/eks/kustomization.yaml')
  assert.ok(!/^\s+- challenge\/?$/m.test(kustomization))
  assert.ok(!kustomization.includes('components:'))
  assert.match(await read('infra/k8s/eks/challenge/kustomization.yaml'), /^kind: Component$/m)
})

// challenge-mode.sh를 가짜 kubectl로 돌립니다. 가짜는 받은 인자를 기록하고 아무것도 바꾸지 않습니다.
const script = (...args) => {
  const dir = mkdtempSync(path.join(os.tmpdir(), 'kubectl-'))
  // Git Bash(Windows)에서도 읽히게 슬래시로 바꿉니다.
  const slash = (p) => p.replaceAll('\\', '/')
  const log = slash(path.join(dir, 'calls.log'))
  const fake = slash(path.join(dir, 'kubectl.sh'))
  writeFileSync(fake, '#!/usr/bin/env bash\n{ printf "%s\\x1f" "$@"; printf "\\n"; } >> "' + log + '"\n')
  try {
    const result = spawnSync('bash', [slash(path.join(eks, 'challenge-mode.sh')), ...args], {
      encoding: 'utf8', windowsHide: true, env: { ...process.env, KUBECTL: 'bash ' + fake },
    })
    const calls = existsSync(log)
      ? readFileSync(log, 'utf8').split('\n').filter(Boolean).map((line) => line.split('\x1f').slice(0, -1))
      : []
    return { ...result, calls }
  } finally {
    rmSync(dir, { recursive: true, force: true })
  }
}
const patches = (calls) => calls.filter((c) => c.includes('patch')).map((c) => ({
  context: c[c.indexOf('--context') + 1],
  app: c[c.indexOf('application') + 1],
  type: c[c.indexOf('--type') + 1],
  body: JSON.parse(c[c.indexOf('-p') + 1]),
}))

// bootstrap.sh가 만드는 두 Application에서 스크립트가 바꾸는 부분만 읽어 객체로 만듭니다.
const bootstrapApps = async () => {
  const bootstrap = await read('infra/k8s/eks/bootstrap.sh')
  const apps = bootstrap.match(/name: gscode-platform-apps\n[\s\S]*?sources:\n\s+- repoURL: \S+\n\s+targetRevision: \S+\n\s+path: (\S+)\n\s+helm:\n\s+valueFiles:\n((?:\s+- \S+\n)+)/)
  assert.ok(apps, 'bootstrap.sh의 gscode-platform-apps 첫 source가 필요합니다')
  const platform = bootstrap.match(/name: gscode-platform\n[\s\S]*?source:\n\s+repoURL: \S+\n\s+targetRevision: \S+\n\s+path: (\S+)\n\s+kustomize:\n/)
  assert.ok(platform, 'bootstrap.sh의 gscode-platform source가 필요합니다')
  return {
    apps: { spec: { sources: [{ path: apps[1], helm: { valueFiles: [...apps[2].matchAll(/- (\S+)/g)].map((m) => m[1].replace('\\$', '$')) } }] } },
    platform: { spec: { source: { path: platform[1], kustomize: { patches: [] } } } },
  }
}
// RFC 6902(test, replace)와 RFC 7396(merge)을 이 검사에 필요한 만큼만 적용합니다.
const pointer = (object, p) => p.split('/').slice(1).reduce((o, key) => o?.[key], object)
const applyJson = (object, ops) => {
  const copy = structuredClone(object)
  for (const op of ops) {
    const parts = op.path.split('/').slice(1)
    if (op.op === 'test') assert.deepEqual(pointer(copy, op.path), op.value, 'test 실패: ' + op.path)
    else if (op.op === 'replace') {
      const parent = pointer(copy, '/' + parts.slice(0, -1).join('/'))
      assert.ok(parts.at(-1) in parent, 'replace 대상이 없습니다: ' + op.path)
      parent[parts.at(-1)] = op.value
    } else assert.fail('지원하지 않는 연산 ' + op.op)
  }
  return copy
}
const applyMerge = (target, patch) => {
  if (patch === null || typeof patch !== 'object' || Array.isArray(patch)) return patch
  const result = { ...(typeof target === 'object' && target && !Array.isArray(target) ? target : {}) }
  for (const [key, value] of Object.entries(patch)) {
    if (value === null) delete result[key]
    else result[key] = applyMerge(result[key], value)
  }
  return result
}

test('--yes 없이는 patch하지 않고 바꿀 내용만 보여 준다', () => {
  const result = script('--context', 'gscode-eks', 'on')
  assert.equal(result.status, 0, result.stderr)
  assert.deepEqual(patches(result.calls), [])
  assert.match(result.stdout, /values-challenge\.yaml/)
  assert.match(result.stdout, /--yes/)
})

test('on은 플랫폼 앱 valueFiles 끝에 values-challenge.yaml을, 플랫폼 공용에 Component challenge를 더한다', async () => {
  const result = script('--context', 'gscode-eks', 'on', '--yes')
  assert.equal(result.status, 0, result.stderr)
  const [apps, platform] = patches(result.calls)
  assert.deepEqual([apps.app, apps.type, apps.context], ['gscode-platform-apps', 'json', 'gscode-eks'])
  assert.deepEqual([platform.app, platform.type], ['gscode-platform', 'merge'])
  const current = await bootstrapApps()
  assert.deepEqual(applyJson(current.apps, apps.body).spec.sources[0].helm.valueFiles, ['$values/platform/values.yaml', 'values-challenge.yaml'])
  const merged = applyMerge(current.platform, platform.body)
  assert.deepEqual(merged.spec.source.kustomize.components, ['challenge'])
  // bootstrap.sh의 다른 kustomize 패치는 그대로 둡니다.
  assert.deepEqual(merged.spec.source.kustomize.patches, [])
  assert.ok(result.calls.some((c) => c.includes('annotate') && c.includes('argocd.argoproj.io/refresh=normal')))
})

test('off는 두 Application을 bootstrap.sh의 평상시 값으로 되돌린다', async () => {
  const current = await bootstrapApps()
  const on = patches(script('--context', 'gscode-eks', 'on', '--yes').calls)
  const result = script('--context', 'gscode-eks', 'off', '--yes')
  assert.equal(result.status, 0, result.stderr)
  const [apps, platform] = patches(result.calls)
  const appsOn = applyJson(current.apps, on[0].body)
  assert.deepEqual(applyJson(appsOn, apps.body), current.apps)
  const platformOn = applyMerge(current.platform, on[1].body)
  assert.deepEqual(applyMerge(platformOn, platform.body), current.platform)
})

test('플랫폼 앱 첫 source가 차트가 아니면 test 연산이 patch를 막는다', async () => {
  const [apps] = patches(script('--context', 'gscode-eks', 'on', '--yes').calls)
  const current = await bootstrapApps()
  current.apps.spec.sources[0].path = 'somewhere/else'
  assert.throws(() => applyJson(current.apps, apps.body), /test 실패/)
})

test('스크립트가 켜는 파일이 저장소에 있다', () => {
  assert.ok(existsSync(path.join(root, 'infra/helm/platform-apps/values-challenge.yaml')))
  assert.ok(existsSync(path.join(eks, 'challenge/kustomization.yaml')))
})

test('컨텍스트·동작이 없거나 로컬 클러스터면 아무것도 부르지 않고 멈춘다', () => {
  for (const args of [['on', '--yes'], ['--context', 'gscode-eks', '--yes'], ['--context', 'docker-desktop', 'on', '--yes'], ['--context', 'gscode-eks', 'up']]) {
    const result = script(...args)
    assert.equal(result.status, 2, args.join(' '))
    assert.deepEqual(result.calls, [], args.join(' '))
  }
})

test('status는 읽기만 한다', () => {
  const result = script('--context', 'gscode-eks', 'status')
  assert.equal(result.status, 0, result.stderr)
  assert.ok(result.calls.length > 0)
  assert.ok(result.calls.every((c) => c.includes('get')), '읽기(get) 말고는 부르지 않습니다')
})

test('Terraform은 challenge_mode로만 platform 노드 max와 RDS 등급을 바꾸고 평상시 값은 그대로 둔다', async () => {
  const variables = await read('infra/terraform/platform/variables.tf')
  const block = (name) => variables.match(new RegExp('variable "' + name + '" \\{\\n([\\s\\S]*?)\\n\\}'))[1]
  assert.match(block('challenge_mode'), /type\s+= bool\n\s+default\s+= false/)
  assert.match(block('challenge_platform_node_max'), /default\s+= 5\n/)
  assert.match(block('challenge_db_instance_class'), /default\s+= "db\.t4g\.medium"/)
  assert.match(block('platform_node_count'), /default = \{ min = 1, desired = 1, max = 3 \}/)
  assert.match(block('db_instance_class'), /default\s+= "db\.t4g\.small"/)
  const eksTf = await read('infra/terraform/platform/eks.tf')
  assert.match(eksTf, /platform_node_max = var\.challenge_mode \? max\(var\.platform_node_count\.max, var\.challenge_platform_node_max\) : var\.platform_node_count\.max/)
  assert.match(eksTf, /platform = merge\(local\.node_group_defaults, \{\n\s+min_size\s+= var\.platform_node_count\.min\n\s+desired_size = var\.platform_node_count\.desired\n\s+max_size\s+= local\.platform_node_max\n/)
  // service 그룹은 챌린지와 상관없이 그대로입니다.
  assert.match(eksTf, /service = merge\(local\.node_group_defaults, \{\n\s+min_size\s+= var\.service_node_count\.min\n\s+desired_size = var\.service_node_count\.desired\n\s+max_size\s+= var\.service_node_count\.max\n/)
  assert.match(await read('infra/terraform/platform/rds.tf'),
    /instance_class = var\.challenge_mode \? var\.challenge_db_instance_class : var\.db_instance_class/)
})
