import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'

// 운영 Envoy Gateway 컨트롤러 Helm 값(envoy-gateway-values.yaml)의 재시작 방지 설정을 파일 값으로 확인합니다(S15P31A406-612).
// 클러스터·Helm 저장소에 접근하지 않습니다. 렌더링 결과는 MR에서 helm template으로 따로 확인했습니다.
const root = new URL('../../../../', import.meta.url)
const values = readFileSync(new URL('infra/k8s/eks/envoy-gateway-values.yaml', root), 'utf8').replaceAll('\r\n', '\n')
const body = values.replace(/^\s*#.*$/gm, '')

const seconds = (key) => {
  const m = body.match(new RegExp(`^\\s+${key}: (\\d+)s$`, 'm'))
  assert.ok(m, `${key}가 초 단위 값으로 있어야 합니다`)
  return Number(m[1])
}

test('리더 선출 시간은 약 50초의 API 끊김을 견디고 client-go 조건을 지킨다', () => {
  assert.match(body, /^config:\n {2}envoyGateway:\n {4}provider:\n {6}type: Kubernetes\n {6}kubernetes:\n {8}leaderElection:\n/m)
  const lease = seconds('leaseDuration')
  const renew = seconds('renewDeadline')
  const retry = seconds('retryPeriod')
  // 2026-11-20 노드가 API와 약 50초 통신하지 못했습니다. 그보다 길게 갱신을 시도해야 리더를 잃지 않습니다.
  assert.ok(renew >= 60, `renewDeadline ${renew}s`)
  // client-go leaderelection: LeaseDuration > RenewDeadline > JitterFactor(1.2) × RetryPeriod
  assert.ok(lease > renew, `leaseDuration ${lease}s > renewDeadline ${renew}s`)
  assert.ok(renew > 1.2 * retry, `renewDeadline ${renew}s > 1.2 × retryPeriod ${retry}s`)
})

test('컨트롤러는 platform 노드에 두고, 생존 확인은 차트 기본값을 쓴다', () => {
  assert.match(body, /^ {2}pod:\n {4}nodeSelector:\n {6}gscode\.kr\/zone: platform$/m)
  // 리더를 잃으면 /healthz가 닫혀 돌아오지 않으므로 확인을 느슨하게 해도 재시작만 늦어집니다(값 파일 주석).
  assert.doesNotMatch(body, /livenessProbe|readinessProbe|startupProbe/)
  assert.match(body, /requests: \{cpu: 50m, memory: 128Mi\}/)
})
