import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

// 배포 플랫폼의 앱 전용 DB 설정(ADR 0035 15절, S15P31A406-387). 운영은 RDS IAM 인증으로 켜고, Terraform 출력 값은 bootstrap.sh가 넣습니다.
const chart = fileURLToPath(new URL('../', import.meta.url))
const helm = process.env.HELM_BINARY || 'helm'
const base = ['--set-string', 'global.imageRegistry=registry.example.invalid',
  '--set-string', 'global.db.host=gscode.abc123.us-east-2.rds.amazonaws.com',
  ...['auth', 'deploymentBackend', 'deploymentFrontend', 'opsBackend', 'opsFrontend']
    .flatMap((name) => ['--set-string', 'images.' + name + '.tag=verification'])]
// bootstrap.sh가 platform-apps Application에 넣는 값과 같습니다.
const bootstrap = ['--set-string', 'global.aws.opsBucket=gscode-ops-123456789012',
  '--set-string', 'appDb.eksCluster=gscode',
  '--set-string', 'appDb.connectRoleArn=arn:aws:iam::123456789012:role/gscode-app-db-connect']
const helmTemplate = (...options) => execFileSync(helm, ['template', 'verification', chart, '--namespace', 'gscode', ...base, ...options], {
  encoding: 'utf8', windowsHide: true, maxBuffer: 4 * 1024 * 1024, stdio: ['ignore', 'pipe', 'pipe'],
}).replaceAll('\r\n', '\n')
const deployment = (yaml, name) => yaml.split(/^---\s*$/m).find((part) => part.includes('\nkind: Deployment\n') &&
  part.includes('\nmetadata:\n  name: ' + name + '\n'))
const env = (part, key) => part.match(new RegExp('- \\{name: ' + key + ', value: "([^"]*)"\\}'))?.[1]

test('배포 플랫폼은 앱 DB를 켜고 운영 RDS IAM 인증 설정을 모두 받는다', () => {
  const part = deployment(helmTemplate(...bootstrap), 'deployment-backend')
  assert.equal(env(part, 'APP_DB_ENABLED'), 'true')
  assert.equal(env(part, 'APP_DB_AUTH'), 'iam')
  // 플랫폼 DB와 같은 RDS이고, CloudWatch 차원은 RDS 주소의 첫 부분(인스턴스 이름)입니다.
  assert.equal(env(part, 'APP_DB_HOST'), 'gscode.abc123.us-east-2.rds.amazonaws.com')
  assert.equal(env(part, 'APP_DB_PORT'), '5432')
  assert.equal(env(part, 'APP_DB_RDS_INSTANCE_ID'), 'gscode')
  assert.equal(env(part, 'APP_DB_EKS_CLUSTER'), 'gscode')
  assert.equal(env(part, 'APP_DB_CONNECT_ROLE_ARN'), 'arn:aws:iam::123456789012:role/gscode-app-db-connect')
  assert.equal(env(part, 'APP_DB_BACKUP_BUCKET'), 'gscode-ops-123456789012')
  assert.equal(env(part, 'AWS_REGION'), 'us-east-2')
  // 운영은 비밀번호·로컬 키·S3 주소를 쓰지 않습니다(DB 제공 계정도 IAM 토큰으로만 로그인).
  for (const key of ['APP_DB_PROVISIONER_PASSWORD', 'APP_DB_LOCAL_PASSWORD_KEY', 'APP_DB_BACKUP_ENDPOINT', 'APP_DB_BACKUP_ACCESS_KEY', 'APP_DB_KUBE_CONTEXT']) {
    assert.doesNotMatch(part, new RegExp('name: ' + key + '\\b'))
  }
})

test('공용 데이터 DB는 운영 기본값 gscode_data로 배포 플랫폼에 넘기고, 비우면 넘기지 않는다', () => {
  assert.equal(env(deployment(helmTemplate(...bootstrap), 'deployment-backend'), 'APP_DB_SHARED_DATA_DATABASE'), 'gscode_data')
  const off = deployment(helmTemplate(...bootstrap, '--set-string', 'appDb.sharedDataDatabase='), 'deployment-backend')
  assert.doesNotMatch(off, /name: APP_DB_SHARED_DATA_DATABASE\b/)
})

test('Athena·오브젝트 스토리지는 공용 역할을 넣었을 때만 버킷·작업 그룹과 함께 배포 플랫폼에 넘긴다', () => {
  assert.doesNotMatch(deployment(helmTemplate(...bootstrap), 'deployment-backend'), /name: DATA_LAKE_ROLE_ARN\b/)
  const on = deployment(helmTemplate(...bootstrap,
    '--set-string', 'dataLake.roleArn=arn:aws:iam::123456789012:role/gscode-app-data',
    '--set-string', 'dataLake.bucket=gscode-data-123456789012',
    '--set-string', 'dataLake.resultsBucket=gscode-athena-results-123456789012',
    '--set-string', 'dataLake.uploadBlockPolicyArn=arn:aws:iam::123456789012:policy/gscode-app-data-upload-block'), 'deployment-backend')
  assert.equal(env(on, 'DATA_LAKE_ROLE_ARN'), 'arn:aws:iam::123456789012:role/gscode-app-data')
  assert.equal(env(on, 'DATA_LAKE_BUCKET'), 'gscode-data-123456789012')
  assert.equal(env(on, 'DATA_LAKE_RESULTS_BUCKET'), 'gscode-athena-results-123456789012')
  assert.equal(env(on, 'DATA_LAKE_GLUE_DATABASE'), 'gscode_data')
  assert.equal(env(on, 'DATA_LAKE_BYTES_PER_QUERY'), '100MB')
  assert.equal(env(on, 'DATA_LAKE_DAILY_QUOTA'), '5GB')
  assert.equal(env(on, 'DATA_LAKE_UPLOAD_BLOCK_POLICY_ARN'), 'arn:aws:iam::123456789012:policy/gscode-app-data-upload-block')
  assert.equal(env(on, 'DATA_LAKE_UPLOAD_FOLDER_QUOTA'), '1GB')
  assert.equal(env(on, 'DATA_LAKE_UPLOAD_DAILY_LIMIT'), '1000')
  assert.equal(env(on, 'DATA_LAKE_UPLOAD_MAX_FILES'), '10000')
  // 앱 DB의 Pod Identity 연결을 같이 쓰므로 앱 DB를 끄면 넘기지 않습니다.
  const off = deployment(helmTemplate(...bootstrap, '--set', 'appDb.enabled=false',
    '--set-string', 'dataLake.roleArn=arn:aws:iam::123456789012:role/gscode-app-data'), 'deployment-backend')
  assert.doesNotMatch(off, /name: DATA_LAKE_ROLE_ARN\b/)
})

test('개발용 샘플 DB는 운영 기본값 gscode_data_sample로 넘기고, 샘플 역할은 Athena·오브젝트 스토리지가 켜져 있을 때만 넘긴다', () => {
  const base = deployment(helmTemplate(...bootstrap), 'deployment-backend')
  assert.equal(env(base, 'SAMPLE_DATA_DATABASE'), 'gscode_data_sample')
  for (const key of ['SAMPLE_DATA_BUCKET', 'SAMPLE_DATA_ROLE_ARN']) {
    assert.doesNotMatch(base, new RegExp('name: ' + key + '\\b'))
  }
  const off = deployment(helmTemplate(...bootstrap, '--set-string', 'sampleData.database='), 'deployment-backend')
  assert.doesNotMatch(off, /name: SAMPLE_DATA_DATABASE\b/)
  const sample = ['--set-string', 'sampleData.database=gscode_data_sample',
    '--set-string', 'sampleData.bucket=gscode-sample-data-123456789012',
    '--set-string', 'sampleData.roleArn=arn:aws:iam::123456789012:role/gscode-app-sample-data']
  const dbOnly = deployment(helmTemplate(...bootstrap, ...sample), 'deployment-backend')
  assert.equal(env(dbOnly, 'SAMPLE_DATA_DATABASE'), 'gscode_data_sample')
  assert.equal(env(dbOnly, 'SAMPLE_DATA_BUCKET'), 'gscode-sample-data-123456789012')
  assert.equal(env(dbOnly, 'SAMPLE_DATA_GLUE_DATABASE'), 'gscode_data_sample')
  assert.doesNotMatch(dbOnly, /name: SAMPLE_DATA_ROLE_ARN/)
  assert.doesNotMatch(dbOnly, /name: SAMPLE_DATA_UPLOAD_/)
  const on = deployment(helmTemplate(...bootstrap, ...sample,
    '--set-string', 'sampleData.uploadBlockPolicyArn=arn:aws:iam::123456789012:policy/gscode-app-sample-data-upload-block',
    '--set-string', 'dataLake.roleArn=arn:aws:iam::123456789012:role/gscode-app-data',
    '--set-string', 'dataLake.bucket=gscode-data-123456789012',
    '--set-string', 'dataLake.resultsBucket=gscode-athena-results-123456789012'), 'deployment-backend')
  assert.equal(env(on, 'SAMPLE_DATA_ROLE_ARN'), 'arn:aws:iam::123456789012:role/gscode-app-sample-data')
  // 앱별 공간 업로드 한도(ADR 0056): 앱 하나에 200MB·하루 500건·파일 2,000개
  assert.equal(env(on, 'SAMPLE_DATA_UPLOAD_BLOCK_POLICY_ARN'), 'arn:aws:iam::123456789012:policy/gscode-app-sample-data-upload-block')
  assert.equal(env(on, 'SAMPLE_DATA_UPLOAD_APP_QUOTA'), '200MB')
  assert.equal(env(on, 'SAMPLE_DATA_UPLOAD_DAILY_LIMIT'), '500')
  assert.equal(env(on, 'SAMPLE_DATA_UPLOAD_MAX_FILES'), '2000')
})

test('중단 백업은 앱 DB IAM 모드이며 최종 삭제에 필요한 Namespace 권한을 부여한다', () => {
  const yaml = helmTemplate(...bootstrap)
  const ops = deployment(yaml, 'ops-backend')
  assert.equal(env(ops, 'OPS_BACKUP_MODE'), 'app-db')
  assert.equal(env(ops, 'OPS_BACKUP_DB_AUTH'), 'iam')
  assert.equal(env(deployment(yaml, 'deployment-backend'), 'APP_IMAGE_REGISTRY'), 'registry.example.invalid')
  const role = yaml.split(/^---\s*$/m).find((part) => part.includes('\nkind: ClusterRole\n') && part.includes('verification-app-lifecycle'))
  assert.match(role, /resources: \["namespaces"\]/)
  assert.match(role, /verbs: \["get", "delete"\]/)
  assert.match(yaml, /name: gscode-platform\n\s+namespace: gscode/)
  // RBAC로 좁힐 수 없는 Namespace 이름은 승인 정책이 app-<번호>로 제한한다.
  const policy = yaml.split(/^---\s*$/m).find((part) => part.includes('\nkind: ValidatingAdmissionPolicy\n'))
  assert.match(policy, /request\.userInfo\.username == 'system:serviceaccount:gscode:gscode-platform'/)
  assert.match(policy, /request\.name\.matches\('\^app-\[1-9\]\[0-9\]\*\$'\)/)
  const binding = yaml.split(/^---\s*$/m).find((part) => part.includes('\nkind: ValidatingAdmissionPolicyBinding\n'))
  assert.match(binding, /policyName: verification-app-namespace-delete/)
  assert.match(binding, /validationActions: \["Deny"\]/)
})

test('백업 버킷은 가이드 버킷 이름에서 만든 운영 관리 버킷을 쓰고, 값을 지정하면 그 값을 쓴다', () => {
  const derived = ['--set-string', 'global.aws.guidesBucket=gscode-guides-123456789012', ...bootstrap.slice(2)]
  assert.equal(env(deployment(helmTemplate(...derived), 'deployment-backend'), 'APP_DB_BACKUP_BUCKET'), 'gscode-ops-123456789012')
  const named = helmTemplate(...bootstrap, '--set-string', 'appDb.backupBucket=custom-backup', '--set-string', 'appDb.rdsInstanceId=custom-db')
  assert.equal(env(deployment(named, 'deployment-backend'), 'APP_DB_BACKUP_BUCKET'), 'custom-backup')
  assert.equal(env(deployment(named, 'deployment-backend'), 'APP_DB_RDS_INSTANCE_ID'), 'custom-db')
})

test('앱 DB 설정은 배포 플랫폼에만 넣는다', () => {
  const yaml = helmTemplate(...bootstrap)
  for (const name of ['auth', 'ops-backend']) {
    assert.doesNotMatch(deployment(yaml, name), /APP_DB_/)
  }
})

test('끄면 APP_DB_ENABLED=false만 넣고 bootstrap 값 없이도 그려진다', () => {
  const part = deployment(helmTemplate('--set', 'appDb.enabled=false'), 'deployment-backend')
  assert.equal(env(part, 'APP_DB_ENABLED'), 'false')
  assert.equal(env(part, 'APP_DB_CONNECT_ROLE_ARN'), undefined)
})

test('켠 채 bootstrap 값이 없으면 그리지 않는다', () => {
  for (const missing of ['appDb.eksCluster', 'appDb.connectRoleArn', 'global.aws.opsBucket']) {
    const options = []
    for (let i = 0; i < bootstrap.length; i += 2) {
      if (!bootstrap[i + 1].startsWith(missing + '=')) options.push(bootstrap[i], bootstrap[i + 1])
    }
    assert.throws(() => helmTemplate(...options), new RegExp(missing.replace('.', '\\.').replace('global\\.aws\\.opsBucket', 'opsBucket')))
  }
})
