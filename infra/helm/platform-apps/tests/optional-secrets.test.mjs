import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

// 운영 관리·인증 서버·배포 플랫폼 비밀값은 SSM에 등록한 뒤 secrets.<앱>.<키>로 하나씩 켭니다(S15P31A406-271, S15P31A406-275).
const chart = fileURLToPath(new URL('../', import.meta.url))
const helm = process.env.HELM_BINARY || 'helm'
const helmArgs = (...options) => ['template', 'verification', chart, '--namespace', 'gscode',
  '--set-string', 'global.imageRegistry=registry.example.invalid', '--set-string', 'global.db.host=db.example.invalid', '--set', 'appDb.enabled=false',
  ...['auth', 'deploymentBackend', 'deploymentFrontend', 'opsBackend', 'opsFrontend']
    .flatMap((name) => ['--set-string', 'images.' + name + '.tag=verification']), ...options]
const render = (...options) => execFileSync(helm, helmArgs(...options), {
  encoding: 'utf8', windowsHide: true, maxBuffer: 4 * 1024 * 1024, stdio: ['ignore', 'pipe', 'pipe'],
}).replaceAll('\r\n', '\n')
const resource = (yaml, kind, name) => yaml.split(/^---\s*$/m).find((part) => part.includes('\nkind: ' + kind + '\n') &&
  part.includes('\nmetadata:\n  name: ' + name + '\n'))
// ExternalSecret data를 [환경 변수, SSM 경로] 쌍으로 읽습니다.
const secretData = (part) => [...part.matchAll(/- secretKey: (\S+)\n\s+remoteRef:\n\s+key: (\S+)/g)].map((m) => [m[1], m[2]])
const envFrom = (part) => [...part.matchAll(/- secretRef: \{name: (\S+)\}/g)].map((m) => m[1])
const on = (...keys) => keys.flatMap((key) => ['--set', 'secrets.' + key + '=true'])
const authKeys = {
  healthCheckToken: ['AUTH_APP_ACCESS_HEALTH_CHECK_TOKEN', 'service-tokens/health-check'],
  prometheusToken: ['AUTH_APP_ACCESS_PROMETHEUS_TOKEN', 'service-tokens/prometheus'],
  // 썸네일 자동 촬영 토큰(ADR 0029) 검증 키. 배포 플랫폼과 같은 SSM 값입니다.
  thumbnailCaptureKey: ['THUMBNAIL_CAPTURE_KEY', 'service-tokens/thumbnail-capture-key'],
  // 로그인 진행 정보 JWE 쿠키 키(ADR 0060). 끄면 auth pod를 1개로 둬야 합니다(S15P31A406-609).
  loginStateKey: ['AUTH_LOGIN_STATE_KEY', 'auth/login-state-key'],
}

const opsKeys = {
  healthCheckToken: ['HEALTH_CHECK_TOKEN', 'service-tokens/health-check'],
  metricsTargetsToken: ['METRICS_TARGETS_TOKEN', 'service-tokens/metrics-targets'],
  prometheusUrl: ['PROMETHEUS_URL', 'ops/prometheus-url'],
  prometheusUsername: ['PROMETHEUS_USERNAME', 'ops/prometheus-username'],
  prometheusPassword: ['PROMETHEUS_PASSWORD', 'ops/prometheus-password'],
  lokiUrl: ['LOKI_URL', 'ops/loki-url'],
  lokiUsername: ['LOKI_USERNAME', 'ops/loki-username'],
  lokiPassword: ['LOKI_PASSWORD', 'ops/loki-password'],
  teamsWebhookUrl: ['TEAMS_WEBHOOK_URL', 'ops/teams-webhook-url'],
  outlookWebhookUrl: ['OUTLOOK_WEBHOOK_URL', 'ops/outlook-webhook-url'],
}
// 배포 플랫폼은 공개 심사 결과를 운영 관리와 같은 Teams·Outlook 웹훅으로 보냅니다(같은 SSM 경로).
const deploymentKeys = {
  teamsWebhookUrl: ['TEAMS_WEBHOOK_URL', 'ops/teams-webhook-url'],
  outlookWebhookUrl: ['OUTLOOK_WEBHOOK_URL', 'ops/outlook-webhook-url'],
  // Argo CD 반영 결과 웹훅(HOOK-04) 토큰. Argo CD의 argocd-notifications-secret과 같은 SSM 값입니다.
  argocdWebhookToken: ['ARGOCD_WEBHOOK_TOKEN', 'deployment/argocd-webhook-token'],
  // 썸네일 자동 촬영 토큰(ADR 0029) 서명 키. 인증 서버와 같은 SSM 값입니다.
  thumbnailCaptureKey: ['THUMBNAIL_CAPTURE_KEY', 'service-tokens/thumbnail-capture-key'],
  // 거버넌스 RAG 판정 LLM key(ADR 0048).
  ragLlmApiKey: ['RAG_LLM_API_KEY', 'deployment/rag-llm-api-key'],
  // 판정 LLM 주소·모델 이름(S15P31A406-572). 공급자를 릴리스 없이 바꿉니다.
  ragLlmBaseUrl: ['RAG_LLM_BASE_URL', 'deployment/rag-llm-base-url'],
  ragLlmModel: ['RAG_LLM_MODEL', 'deployment/rag-llm-model'],
}
// SSM에 값을 등록하기 전이라 운영 기본값에서 끈 키입니다(없음).
const deploymentOffByDefault = []
// deployment-env에 늘 있는 값입니다.
const deploymentBase = [
  ['GITLAB_TOKEN', '/gscode/prod/deployment/gitlab-token'],
  ['JENKINS_BASE_URL', '/gscode/prod/deployment/jenkins-base-url'],
  ['JENKINS_API_TOKEN', '/gscode/prod/deployment/jenkins-api-token'],
  ['JENKINS_WEBHOOK_TOKEN', '/gscode/prod/deployment/jenkins-webhook-token'],
  ['ARGOCD_TOKEN', '/gscode/prod/deployment/argocd-token'],
]
// 운영 기본값은 모두 켜져 있으므로(2026-10-27), 키를 하나씩 켜는 동작은 모두 끈 상태에서 시작해 검사합니다.
const allOff = [...Object.keys(authKeys).map((key) => 'auth.' + key), ...Object.keys(opsKeys).map((key) => 'ops.' + key),
  ...Object.keys(deploymentKeys).map((key) => 'deployment.' + key)]
  .flatMap((key) => ['--set', 'secrets.' + key + '=false']).concat(['--set', 'replicas.auth=1'])
const renderFromOff = (...options) => render(...allOff, ...options)

test('모두 끄면 ops-env를 만들지 않고, 운영 관리에 envFrom이 없으며 auth-env는 개발용·회사 OIDC 값만 읽는다', () => {
  const yaml = renderFromOff()
  assert.equal(resource(yaml, 'ExternalSecret', 'ops-env'), undefined)
  assert.ok(!yaml.includes('ops-env'))
  assert.deepEqual(envFrom(resource(yaml, 'Deployment', 'ops-backend')), [])
  assert.deepEqual(envFrom(resource(yaml, 'Deployment', 'auth')), ['auth-env'])
  assert.deepEqual(secretData(resource(yaml, 'ExternalSecret', 'auth-env')), [
    ['AUTH_OIDC_DEV_ISSUER_URI', '/gscode/prod/auth/oidc/dev/issuer-uri'],
    ['AUTH_OIDC_DEV_CLIENT_ID', '/gscode/prod/auth/oidc/dev/client-id'],
    ['AUTH_OIDC_DEV_CLIENT_SECRET', '/gscode/prod/auth/oidc/dev/client-secret'],
    ['AUTH_OIDC_CORP_ISSUER_URI', '/gscode/prod/auth/oidc/corp/issuer-uri'],
    ['AUTH_OIDC_CORP_CLIENT_ID', '/gscode/prod/auth/oidc/corp/client-id'],
    ['AUTH_OIDC_CORP_CLIENT_SECRET', '/gscode/prod/auth/oidc/corp/client-secret'],
  ])
  assert.deepEqual(secretData(resource(yaml, 'ExternalSecret', 'deployment-env')), deploymentBase)
})

test('운영 관리 비밀값을 하나 켜면 그 키만 담은 ops-env를 만들고 운영 관리만 envFrom으로 읽는다', () => {
  const yaml = renderFromOff(...on('ops.teamsWebhookUrl'))
  const external = resource(yaml, 'ExternalSecret', 'ops-env')
  assert.ok(external, 'ExternalSecret/ops-env가 필요합니다')
  assert.match(external, /kind: ClusterSecretStore\n\s+name: gscode-parameter-store/)
  assert.match(external, /target:\n\s+name: ops-env/)
  assert.deepEqual(secretData(external), [['TEAMS_WEBHOOK_URL', '/gscode/prod/ops/teams-webhook-url']])
  assert.deepEqual(envFrom(resource(yaml, 'Deployment', 'ops-backend')), ['ops-env'])
  assert.deepEqual(envFrom(resource(yaml, 'Deployment', 'deployment-backend')), ['deployment-env'])
  assert.deepEqual(envFrom(resource(yaml, 'Deployment', 'auth')), ['auth-env'])
})

test('운영 관리 비밀값을 모두 켜면 환경 변수마다 정해진 SSM 경로를 읽는다', () => {
  const yaml = render(...on(...Object.keys(opsKeys).map((key) => 'ops.' + key)), '--set-string', 'global.ssmPrefix=/gscode/staging')
  assert.deepEqual(secretData(resource(yaml, 'ExternalSecret', 'ops-env')),
    Object.values(opsKeys).map(([env, path]) => [env, '/gscode/staging/' + path]))
})

test('인증 서버 서비스 토큰을 켜면 auth-env에 더하고, 운영 관리와 같은 헬스체크 경로를 읽는다', () => {
  const yaml = renderFromOff(...on('auth.healthCheckToken', 'auth.prometheusToken', 'ops.healthCheckToken'))
  assert.deepEqual(secretData(resource(yaml, 'ExternalSecret', 'auth-env')).slice(6), [
    ['AUTH_APP_ACCESS_HEALTH_CHECK_TOKEN', '/gscode/prod/service-tokens/health-check'],
    ['AUTH_APP_ACCESS_PROMETHEUS_TOKEN', '/gscode/prod/service-tokens/prometheus'],
  ])
  assert.deepEqual(secretData(resource(yaml, 'ExternalSecret', 'ops-env')),
    [['HEALTH_CHECK_TOKEN', '/gscode/prod/service-tokens/health-check']])
})

test('배포 플랫폼 웹훅을 켜면 deployment-env에 더하고, 운영 관리와 같은 SSM 경로를 읽는다', () => {
  const yaml = renderFromOff(...on('deployment.teamsWebhookUrl', 'deployment.outlookWebhookUrl'))
  assert.deepEqual(secretData(resource(yaml, 'ExternalSecret', 'deployment-env')), [
    ...deploymentBase,
    ['TEAMS_WEBHOOK_URL', '/gscode/prod/ops/teams-webhook-url'],
    ['OUTLOOK_WEBHOOK_URL', '/gscode/prod/ops/outlook-webhook-url'],
  ])
  assert.deepEqual(envFrom(resource(yaml, 'Deployment', 'deployment-backend')), ['deployment-env'])
  assert.equal(resource(yaml, 'ExternalSecret', 'ops-env'), undefined)
  assert.deepEqual(envFrom(resource(yaml, 'Deployment', 'ops-backend')), [])
})

test('배포 플랫폼 웹훅은 하나만 켤 수도 있다', () => {
  const yaml = renderFromOff(...on('deployment.outlookWebhookUrl'))
  assert.deepEqual(secretData(resource(yaml, 'ExternalSecret', 'deployment-env')),
    [...deploymentBase, ['OUTLOOK_WEBHOOK_URL', '/gscode/prod/ops/outlook-webhook-url']])
})

test('인증 서버 토큰만 켜면 ops-env는 만들지 않는다', () => {
  const yaml = renderFromOff(...on('auth.healthCheckToken'))
  assert.equal(resource(yaml, 'ExternalSecret', 'ops-env'), undefined)
  assert.deepEqual(envFrom(resource(yaml, 'Deployment', 'ops-backend')), [])
})

test('운영 기본값은 인증 서버 비밀값 6개, 운영 관리 비밀값 10개, 배포 플랫폼 알림 웹훅 2개와 촬영 키를 읽는다', () => {
  const yaml = render()
  assert.deepEqual(secretData(resource(yaml, 'ExternalSecret', 'auth-env')), [
    ['AUTH_OIDC_DEV_ISSUER_URI', '/gscode/prod/auth/oidc/dev/issuer-uri'],
    ['AUTH_OIDC_DEV_CLIENT_ID', '/gscode/prod/auth/oidc/dev/client-id'],
    ['AUTH_OIDC_DEV_CLIENT_SECRET', '/gscode/prod/auth/oidc/dev/client-secret'],
    ['AUTH_OIDC_CORP_ISSUER_URI', '/gscode/prod/auth/oidc/corp/issuer-uri'],
    ['AUTH_OIDC_CORP_CLIENT_ID', '/gscode/prod/auth/oidc/corp/client-id'],
    ['AUTH_OIDC_CORP_CLIENT_SECRET', '/gscode/prod/auth/oidc/corp/client-secret'],
    ...Object.values(authKeys).map(([env, path]) => [env, '/gscode/prod/' + path]),
  ])
  assert.deepEqual(secretData(resource(yaml, 'ExternalSecret', 'ops-env')),
    Object.values(opsKeys).map(([env, path]) => [env, '/gscode/prod/' + path]))
  assert.deepEqual(envFrom(resource(yaml, 'Deployment', 'ops-backend')), ['ops-env'])
  assert.deepEqual(envFrom(resource(yaml, 'Deployment', 'auth')), ['auth-env'])
  assert.deepEqual(envFrom(resource(yaml, 'Deployment', 'deployment-backend')), ['deployment-env'])
  assert.deepEqual(secretData(resource(yaml, 'ExternalSecret', 'deployment-env')),
    [...deploymentBase, ...Object.entries(deploymentKeys).filter(([key]) => !deploymentOffByDefault.includes(key))
      .map(([, [env, path]]) => [env, '/gscode/prod/' + path])])
})

test('Argo CD 웹훅 토큰은 운영 기본값으로 켜져 있고, 하나만 켜도 deployment-env에 ARGOCD_WEBHOOK_TOKEN을 더한다', () => {
  assert.ok(render().includes('ARGOCD_WEBHOOK_TOKEN'))
  const yaml = renderFromOff(...on('deployment.argocdWebhookToken'))
  assert.deepEqual(secretData(resource(yaml, 'ExternalSecret', 'deployment-env')),
    [...deploymentBase, ['ARGOCD_WEBHOOK_TOKEN', '/gscode/prod/deployment/argocd-webhook-token']])
})

test('썸네일 촬영 비밀키는 인증 서버와 배포 플랫폼이 같은 SSM 경로를 읽고, 하나만 켤 수도 있다', () => {
  const capture = ['THUMBNAIL_CAPTURE_KEY', '/gscode/prod/service-tokens/thumbnail-capture-key']
  const yaml = render()
  assert.ok(secretData(resource(yaml, 'ExternalSecret', 'auth-env')).some(([env, path]) => env === capture[0] && path === capture[1]))
  assert.ok(secretData(resource(yaml, 'ExternalSecret', 'deployment-env')).some(([env, path]) => env === capture[0] && path === capture[1]))

  const captureOnly = renderFromOff(...on('deployment.thumbnailCaptureKey'))
  assert.deepEqual(secretData(resource(captureOnly, 'ExternalSecret', 'deployment-env')), [...deploymentBase, capture])
  assert.ok(!resource(captureOnly, 'ExternalSecret', 'auth-env').includes('thumbnail-capture-key'))
})

test('RAG 판정 LLM key는 운영 기본값에서 켜져 있고, 켜면 deployment-env에만 RAG_LLM_API_KEY를 더한다', () => {
  assert.ok(resource(render(), 'ExternalSecret', 'deployment-env').includes('RAG_LLM_API_KEY'))
  for (const app of ['auth-env', 'ops-env']) {
    assert.ok(!resource(render(), 'ExternalSecret', app).includes('RAG_LLM_API_KEY'), app)
  }
  const yaml = renderFromOff(...on('deployment.ragLlmApiKey'))
  assert.deepEqual(secretData(resource(yaml, 'ExternalSecret', 'deployment-env')),
    [...deploymentBase, ['RAG_LLM_API_KEY', '/gscode/prod/deployment/rag-llm-api-key']])
  assert.ok(!resource(yaml, 'ExternalSecret', 'auth-env').includes('RAG_LLM_API_KEY'))
  assert.equal(resource(yaml, 'ExternalSecret', 'ops-env'), undefined)
})

test('없는 비밀값 키를 켜면 렌더링을 멈춘다', () => {
  assert.throws(() => render(...on('ops.slackWebhookUrl')), /secrets\.ops\.slackWebhookUrl는 없는 비밀값입니다/)
  assert.throws(() => render(...on('deployment.slackWebhookUrl')), /secrets\.deployment\.slackWebhookUrl는 없는 비밀값입니다/)
})
