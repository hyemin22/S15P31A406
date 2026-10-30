import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

const chart = fileURLToPath(new URL('../', import.meta.url))
const helm = (...options) => execFileSync(process.env.HELM_BINARY || 'helm', [
  'template', 'verification', chart, '--namespace', 'gscode',
  '--set-string', 'global.imageRegistry=registry.example.invalid',
  '--set-string', 'global.db.host=db.example.invalid', '--set', 'appDb.enabled=false',
  '--set-string', 'global.hosts.auth=auth.example.invalid',
  '--set-string', 'global.jwt.issuer=https://platform-issuer.example.invalid',
  '--set-string', 'global.ssmPrefix=/gscode/company-verification',
  ...['auth', 'deploymentBackend', 'deploymentFrontend', 'opsBackend', 'opsFrontend']
    .flatMap((name) => ['--set-string', 'images.' + name + '.tag=verification']),
  ...options,
], { encoding: 'utf8', windowsHide: true, maxBuffer: 4 * 1024 * 1024, stdio: ['ignore', 'pipe', 'pipe'] })
const render = (...options) => helm(...options).replaceAll('\r\n', '\n')
const resource = (yaml, kind, name) => yaml.split(/^---\s*$/m).find((part) =>
  part.includes('\nkind: ' + kind + '\n') && part.includes('\nmetadata:\n  name: ' + name + '\n'))
const oidcSecrets = (yaml) => [...resource(yaml, 'ExternalSecret', 'auth-env')
  .matchAll(/- secretKey: (AUTH_OIDC_\S+)\n\s+remoteRef:\n\s+key: (\S+)/g)]
  .map((match) => [match[1], match[2]])
const ssm = (registration) => ['ISSUER_URI', 'CLIENT_ID', 'CLIENT_SECRET'].map((key) => [
  'AUTH_OIDC_' + registration.toUpperCase() + '_' + key,
  '/gscode/company-verification/auth/oidc/' + registration + '/' + key.toLowerCase().replaceAll('_', '-'),
])

test('기본값은 개발용·회사 Entra를 모두 켠다', () => {
  const yaml = render()
  const auth = resource(yaml, 'Deployment', 'auth')
  assert.match(auth, /name: SPRING_PROFILES_ACTIVE, value: "prod"/)
  assert.match(auth, /name: AUTH_JWT_ISSUER, value: "https:\/\/platform-issuer\.example\.invalid"/)
  assert.match(auth, /name: AUTH_OIDC_DEV_ENABLED, value: "true"/)
  assert.match(auth, /secretRef: \{name: auth-env\}/)
  assert.doesNotMatch(auth, /name: AUTH_OIDC_\w*CLIENT_SECRET/)
  assert.deepEqual(oidcSecrets(yaml), [...ssm('dev'), ...ssm('corp')])
  for (const name of ['deployment-backend', 'ops-backend', 'deployment-frontend', 'ops-frontend']) {
    assert.doesNotMatch(resource(yaml, 'Deployment', name), /secretRef: \{name: auth-env\}|AUTH_OIDC_/)
  }
  assert.doesNotMatch(yaml, /AUTH_SAML_|saml-metadata-location|saml-entity-id|auth\/oidc-issuer-uri|AUTH_OIDC_REDIRECT_URI|AUTH_OIDC_SUBJECT_CLAIM/)
})

test('회사를 끄면 회사 SSM 경로를 빼고, 개발용을 끄면 개발용 경로를 빼고 서버에도 끈다고 알린다', () => {
  assert.deepEqual(oidcSecrets(render('--set', 'global.oidc.corp.enabled=false')), ssm('dev'))
  const corpOnly = render('--set', 'global.oidc.corp.enabled=true', '--set', 'global.oidc.dev.enabled=false')
  assert.deepEqual(oidcSecrets(corpOnly), ssm('corp'))
  assert.match(resource(corpOnly, 'Deployment', 'auth'), /name: AUTH_OIDC_DEV_ENABLED, value: "false"/)
})

test('두 등록 정보를 모두 끄면 렌더링을 거절한다', () => {
  assert.throws(() => render('--set', 'global.oidc.dev.enabled=false', '--set', 'global.oidc.corp.enabled=false'), /하나는 켜야 합니다/)
})

test('등록 정보별 사번 클레임 매핑을 배포 설정에 반영한다', () => {
  const auth = resource(render('--set-string', 'global.oidc.corp.employeeNumberClaim=extension_employeeNo'), 'Deployment', 'auth')
  assert.match(auth, /name: AUTH_OIDC_CORP_EMPLOYEE_NUMBER_CLAIM, value: "extension_employeeNo"/)
  assert.match(auth, /name: AUTH_OIDC_DEV_EMPLOYEE_NUMBER_CLAIM, value: "employeeNo"/)
  assert.match(auth, /name: AUTH_PUBLIC_ORIGIN, value: "https:\/\/auth\.example\.invalid"/)
})
