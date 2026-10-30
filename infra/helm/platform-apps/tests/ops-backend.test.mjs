import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

// 운영 관리 백엔드는 실제 구현으로 뜨고 가짜 구현을 허용하지 않습니다(S15P31A406-329). 가짜가 남으면 FakeImplementationGuard가 기동을 막습니다.
const chart = fileURLToPath(new URL('../', import.meta.url))
const helm = process.env.HELM_BINARY || 'helm'
const render = (...options) => execFileSync(helm, ['template', 'verification', chart, '--namespace', 'gscode',
  '--set-string', 'global.imageRegistry=registry.example.invalid', '--set-string', 'global.db.host=db.example.invalid', '--set', 'appDb.enabled=false',
  ...['auth', 'deploymentBackend', 'deploymentFrontend', 'opsBackend', 'opsFrontend']
    .flatMap((name) => ['--set-string', 'images.' + name + '.tag=verification']), ...options], {
  encoding: 'utf8', windowsHide: true, maxBuffer: 4 * 1024 * 1024,
}).replaceAll('\r\n', '\n')
const deployment = (yaml, name) => yaml.split(/^---\s*$/m).find((part) => part.includes('\nkind: Deployment\n') &&
  part.includes('\nmetadata:\n  name: ' + name + '\n'))
const env = (part, key) => part.match(new RegExp('- \{name: ' + key + ', value: "([^"]*)"\}'))?.[1]
const guides = ['--set-string', 'global.aws.guidesBucket=gscode-guides-123456789012']

test('운영 관리 백엔드는 pod 1개로 뜨고 가짜 구현을 허용하지 않는다', () => {
  const part = deployment(render(), 'ops-backend')
  assert.ok(part, 'ops-backend Deployment가 필요합니다')
  assert.match(part, /\n {2}replicas: 1\n/)
  assert.equal(env(part, 'OPS_ALLOW_FAKES'), 'false')
  assert.equal(env(part, 'OPS_WEB_BASE_URL'), 'https://admin.gscode.co.kr')
  // 관리자가 아닌 담당자에게 보내는 메일은 포털 앱 상세를 링크합니다(S15P31A406-331).
  assert.equal(env(part, 'PORTAL_WEB_BASE_URL'), 'https://gscode.co.kr')
  assert.equal(env(part, 'SERVICE_BASE_DOMAIN'), 'gscode.co.kr')
})

test('운영 관리 백엔드는 운영 DB에서 기동할 때 DDL을 실행하지 않는다', () => {
  // 앱은 schema.sql을 실행하지 않지만(ADR 0026), 기동 때 실행하던 이전 이미지로 되돌려도 운영 RDS의 공유 테이블을 건드리지 않게 막습니다.
  assert.equal(env(deployment(render(), 'ops-backend'), 'SQL_INIT_MODE'), 'never')
})

test('가짜 구현 허용을 켜면 true를 넣고, 다른 백엔드에는 넣지 않는다', () => {
  const yaml = render('--set', 'ops.allowFakes=true')
  assert.equal(env(deployment(yaml, 'ops-backend'), 'OPS_ALLOW_FAKES'), 'true')
  for (const name of ['auth', 'deployment-backend']) {
    assert.equal(env(deployment(yaml, name), 'OPS_ALLOW_FAKES'), undefined)
  }
})

test('운영 관리 백엔드는 가이드 버킷 이름에서 만든 운영 관리 버킷으로 실제 백업·앱 테이블 삭제를 켠다', () => {
  const yaml = render(...guides)
  const part = deployment(yaml, 'ops-backend')
  assert.equal(env(part, 'OPS_BACKUP_MODE'), 'shared-db')
  assert.equal(env(part, 'OPS_SHARED_TABLES_MODE'), 'jdbc')
  assert.equal(env(part, 'OPS_BACKUP_S3_BUCKET'), 'gscode-ops-123456789012')
  assert.equal(env(part, 'OPS_BACKUP_S3_REGION'), 'us-east-2')
  // 같은 RDS를 앱 전용 계정(테이블 소유자)으로 덤프·삭제합니다. 비밀번호는 다른 백엔드와 같은 Secret에서 읽습니다.
  assert.equal(env(part, 'OPS_BACKUP_DB_HOST'), 'db.example.invalid')
  assert.equal(env(part, 'OPS_BACKUP_DB_NAME'), 'gscode')
  assert.equal(env(part, 'OPS_BACKUP_DB_USERNAME'), 'gscode_app')
  assert.equal(env(part, 'OPS_BACKUP_DB_SSL_MODE'), 'require')
  assert.match(part, /- name: OPS_BACKUP_DB_PASSWORD\n\s+valueFrom: \{secretKeyRef: \{name: db-app, key: password\}\}/)
  assert.equal(env(deployment(yaml, 'deployment-backend'), 'OPS_BACKUP_MODE'), undefined)
})

test('운영 관리 버킷을 지정하면 그 버킷을 쓰고, 버킷을 정할 수 없으면 백업 설정을 넣지 않는다', () => {
  const named = render('--set-string', 'global.aws.opsBucket=custom-ops', ...guides)
  assert.equal(env(deployment(named, 'ops-backend'), 'OPS_BACKUP_S3_BUCKET'), 'custom-ops')
  for (const yaml of [render(), render('--set-string', 'global.aws.guidesBucket=custom-guides')]) {
    const part = deployment(yaml, 'ops-backend')
    assert.equal(env(part, 'OPS_BACKUP_MODE'), undefined)
    assert.doesNotMatch(part, /OPS_BACKUP_DB_PASSWORD/)
  }
})
