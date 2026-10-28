import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

const chart = fileURLToPath(new URL('../', import.meta.url))
const render = () => execFileSync(process.env.HELM_BINARY || 'helm', [
  'template', 'verification', chart, '--namespace', 'gscode',
  '--set-string', 'global.imageRegistry=registry.example.invalid',
  '--set-string', 'global.db.host=db.example.invalid',
  '--set-string', 'global.hosts.auth=auth.example.invalid',
  '--set-string', 'global.jwt.issuer=https://platform-issuer.example.invalid',
  '--set-string', 'global.ssmPrefix=/gscode/company-verification',
  '--set-string', 'global.oidc.employeeNumberClaim=extension_employeeNo',
  ...['auth', 'deploymentBackend', 'deploymentFrontend', 'opsBackend', 'opsFrontend']
    .flatMap((name) => ['--set-string', 'images.' + name + '.tag=verification']),
], { encoding: 'utf8', windowsHide: true, maxBuffer: 4 * 1024 * 1024 }).replaceAll('\r\n', '\n')
const resource = (yaml, kind, name) => yaml.split(/^---\s*$/m).find((part) =>
  part.includes('\nkind: ' + kind + '\n') && part.includes('\nmetadata:\n  name: ' + name + '\n'))

test('회사 OIDC 자격증명은 환경별 SSM에서 인증 서버에만 주입하고 플랫폼 JWT 발급자는 별도로 유지한다', () => {
  const yaml = render()
  const auth = resource(yaml, 'Deployment', 'auth')
  assert.match(auth, /name: SPRING_PROFILES_ACTIVE, value: "prod"/)
  assert.match(auth, /name: AUTH_JWT_ISSUER, value: "https:\/\/platform-issuer\.example\.invalid"/)
  assert.match(auth, /secretRef: \{name: auth-env\}/)
  assert.doesNotMatch(auth, /name: AUTH_OIDC_CLIENT_SECRET/)
  const secret = resource(yaml, 'ExternalSecret', 'auth-env')
  const oidc = [...secret.matchAll(/- secretKey: (AUTH_OIDC_\S+)\n\s+remoteRef:\n\s+key: (\S+)/g)]
    .map((match) => [match[1], match[2]])
  assert.deepEqual(oidc, [
    ['AUTH_OIDC_ISSUER_URI', '/gscode/company-verification/auth/oidc-issuer-uri'],
    ['AUTH_OIDC_CLIENT_ID', '/gscode/company-verification/auth/oidc-client-id'],
    ['AUTH_OIDC_CLIENT_SECRET', '/gscode/company-verification/auth/oidc-client-secret'],
  ])
  for (const name of ['deployment-backend', 'ops-backend', 'deployment-frontend', 'ops-frontend']) {
    assert.doesNotMatch(resource(yaml, 'Deployment', name), /secretRef: \{name: auth-env\}|AUTH_OIDC_CLIENT_SECRET/)
  }
  assert.doesNotMatch(yaml, /AUTH_SAML_|saml-metadata-location|saml-entity-id/)
})

test('등록된 인증 호스트 콜백과 회사별 사번 클레임 매핑을 배포 설정에 반영한다', () => {
  const auth = resource(render(), 'Deployment', 'auth')
  assert.match(auth, /name: AUTH_OIDC_REDIRECT_URI, value: "https:\/\/auth\.example\.invalid\/api\/v1\/auth\/sso\/acs"/)
  assert.match(auth, /name: AUTH_OIDC_SUBJECT_CLAIM, value: "oid"/)
  assert.match(auth, /name: AUTH_OIDC_EMPLOYEE_NUMBER_CLAIM, value: "extension_employeeNo"/)
})
