import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'

// 운영 EKS의 NetworkPolicy가 실제로 적용되는 설정인지 파일 값으로 확인합니다(S15P31A406-552, V4-EDGE-02).
// Terraform init·plan, 클러스터·AWS 접근 없이 저장소 파일만 읽습니다. 실행: node --test infra/k8s/eks/tests/*.test.mjs
const root = new URL('../../../../', import.meta.url)
const read = (path) => readFileSync(new URL(path, root), 'utf8').replaceAll('\r\n', '\n')

// open 위치의 여는 괄호와 짝이 맞는 닫는 괄호까지를 돌려줍니다. 따옴표 안과 # 주석의 괄호는 세지 않습니다.
const balanced = (text, open) => {
  const pairs = { '{': '}', '(': ')', '[': ']' }
  const stack = []
  let quoted = false
  for (let i = open; i < text.length; i++) {
    const c = text[i]
    if (quoted) {
      if (c === '\\') i++
      else if (c === '"') quoted = false
    } else if (c === '"') {
      quoted = true
    } else if (c === '#') {
      i = text.indexOf('\n', i)
      if (i < 0) break
    } else if (pairs[c]) {
      stack.push(pairs[c])
    } else if (c === stack.at(-1)) {
      stack.pop()
      if (stack.length === 0) return text.slice(open, i + 1)
    }
  }
  throw new Error('괄호가 맞지 않습니다')
}

// 블록에서 깊이 1(바로 아래)의 줄만 남깁니다. 중첩 블록(env = { ... }) 안의 키와 구분합니다.
const topLevel = (block) => {
  let depth = 0
  const lines = []
  for (const line of block.slice(1, -1).split('\n')) {
    if (depth === 0) lines.push(line.trim())
    for (const c of line.replace(/"[^"]*"/g, '')) {
      if ('{(['.includes(c)) depth++
      else if ('})]'.includes(c)) depth--
    }
  }
  return lines
}

const vpcCniConfig = () => {
  const eks = read('infra/terraform/platform/eks.tf')
  const addon = eks.match(/^\s*vpc-cni = \{/m)
  assert.ok(addon, 'eks.tf에 vpc-cni 애드온이 있어야 합니다')
  const block = balanced(eks, addon.index + addon[0].length - 1)
  const values = block.match(/configuration_values = jsonencode\(/)
  assert.ok(values, 'vpc-cni 애드온에 configuration_values = jsonencode(...)가 있어야 합니다')
  return balanced(block, values.index + values[0].length)
}

test('vpc-cni 애드온이 네트워크 정책 기능을 최상위 키로 켠다', () => {
  const config = vpcCniConfig()
  // 애드온 스키마는 최상위 enableNetworkPolicy만 읽습니다. env 안에 두면 에이전트가 --enable-network-policy=false로 남습니다.
  assert.ok(topLevel(config).includes('enableNetworkPolicy = "true"'), config)
  assert.doesNotMatch(config, /NETWORK_POLICY_ENFORCING_MODE\s*=\s*"strict"/,
    'strict 모드는 정책이 없는 pod까지 막으므로 정책을 모두 준비하기 전에는 쓰지 않습니다')
})

test('네트워크 정책을 켜도 prefix delegation 설정은 그대로다', () => {
  const config = vpcCniConfig()
  assert.match(config, /ENABLE_PREFIX_DELEGATION = "true"/)
  assert.match(config, /WARM_PREFIX_TARGET\s+= "1"/)
})

test('Argo CD 차트가 구성 요소별 NetworkPolicy를 만들고 기본 거부는 쓰지 않는다', () => {
  const values = read('infra/k8s/eks/argocd-values.yaml')
  const global = values.match(/^global:\n((?: {2}.*\n|\n)*)/m)
  assert.ok(global, 'argocd-values.yaml에 global이 있어야 합니다')
  assert.match(global[1], /^ {2}networkPolicy:\n {4}create: true\n {4}defaultDenyIngress: false$/m)
})

test('정적 게이트웨이 정책은 Envoy 프록시 pod에서 오는 세 포트를 모두 허용한다', () => {
  const manifest = read('infra/k8s/platform/static-gateway/static-gateway.yaml')
  const docs = manifest.split(/^---$/m)
  const policy = docs.find((doc) => /^kind: NetworkPolicy$/m.test(doc))
  const deployment = docs.find((doc) => /^kind: Deployment$/m.test(doc))
  assert.ok(policy && deployment)

  // Envoy Gateway는 프록시 pod를 컨트롤러 Namespace(envoy-gateway-system)에 app.kubernetes.io/component: proxy 라벨로 띄웁니다.
  assert.match(policy, /namespaceSelector:\n\s+matchLabels:\n\s+kubernetes\.io\/metadata\.name: envoy-gateway-system\n/)
  assert.match(policy, /podSelector:\n\s+matchLabels:\n\s+app\.kubernetes\.io\/component: proxy\n/)
  assert.match(policy, /policyTypes: \['Ingress'\]/)

  // 정책의 이름 붙은 포트가 컨테이너 포트 이름과 맞아야 합니다. 맞지 않으면 그 포트로 가는 Envoy 요청이 막힙니다.
  const containerPorts = [...deployment.matchAll(/- name: ([a-z-]+)\n\s+containerPort: \d+/g)].map((m) => m[1]).sort()
  const policyPorts = [...policy.matchAll(/- port: ([a-z-]+)/g)].map((m) => m[1]).sort()
  assert.deepEqual(policyPorts, containerPorts)
  assert.deepEqual(containerPorts, ['app-shell', 'http', 'not-found'])
})

test('Envoy 프록시가 정책이 허용하는 Namespace에 뜬다', () => {
  // 운영 Envoy Gateway는 envoy-gateway-system에 설치하고(bootstrap.sh), 프록시 Service(gscode-gateway)도 그곳에 있습니다.
  const bootstrap = read('infra/k8s/eks/bootstrap.sh')
  assert.match(bootstrap, /upgrade --install eg oci:\/\/docker\.io\/envoyproxy\/gateway-helm[^\n]*\\\n\s+-n envoy-gateway-system/)
  // 프록시를 Gateway Namespace에 띄우는 모드(GatewayNamespace)를 켜면 정책의 namespaceSelector도 바꿔야 합니다.
  assert.doesNotMatch(read('infra/k8s/eks/envoy-gateway-values.yaml'), /GatewayNamespace/)
})
