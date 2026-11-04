// 앱 Job(apps/<도메인>-<프로젝트 ID>)이 모두 함께 쓰는 표준 파이프라인입니다. Verify → Build → Lint → Test → Push Image → Security Scan 순서로 실행합니다.
// Lint와 Trivy 검사(비밀정보는 Verify, 취약점은 Security Scan)는 확실한 위반만 실패시키고 나머지는 경고로 남깁니다(ADR 0047).
// 단계의 실제 동작은 ci/ 스크립트에 있습니다. 사용자 코드(빌드 스크립트, 테스트)는 Jenkins가 아니라 단계마다 새로 띄우는 일회용 컨테이너에서 실행합니다(ADR 0013).
// 빌드·테스트 명령과 로그 수준은 이 파이프라인이 정합니다. 사용자 저장소의 Jenkinsfile, Dockerfile, package.json scripts는 쓰지 않습니다.
// 개발 배포는 웹훅을 받은 배포 플랫폼과 Argo CD가 하므로 이 파이프라인에는 배포 단계가 없습니다(S15P31A406-147).
// 끝나면 결과와 관계없이 단계별 결과를 빌드 첨부 파일(pipeline-result.json)로 남기고, 같은 내용을 배포 플랫폼 웹훅(HOOK-01)으로 보냅니다.
// 배포 플랫폼은 진행 상황(DEP-06)을 이 첨부 파일에서 읽으므로, 필드를 바꾸면 deployment/backend의 PipelineReport도 함께 고칩니다.

// 아래 stage 이름과 같은 순서로 둡니다. 실패로 실행하지 못한 단계는 NOT_RUN으로 남깁니다.
PIPELINE_STAGES = ['Verify', 'Build', 'Lint', 'Test', 'Push Image', 'Security Scan']
// 결과 파일에 남기는 경고 수의 상한입니다. 전체 건수는 warningCount에 남깁니다.
MAX_WARNINGS = 100
stageResults = []

pipeline {
  agent any
  options {
    timeout(time: 30, unit: 'MINUTES')
  }
  environment {
    CI_SCRIPTS = '/opt/gscode/ci'
    CI_APP_JOB = "${env.JOB_BASE_NAME}"
    CI_BUILD_NAME = "${env.JOB_BASE_NAME}-${env.BUILD_NUMBER}"
    // 단계끼리 결과(커밋, 앱 종류, 산출물 참조)를 넘기는 Jenkins 쪽 폴더입니다. 사용자 코드는 이 폴더를 볼 수 없습니다.
    CI_STATE = "${env.WORKSPACE}/.gscode/${env.BUILD_NUMBER}"
  }
  stages {
    stage('Verify') {
      steps {
        script {
          runStage('Verify') {
            env.IMAGE_TAG = imageTag()
            withCredentials([string(credentialsId: 'gscode-gitlab-clone-token', variable: 'GITLAB_TOKEN')]) {
              sh 'bash "$CI_SCRIPTS/checkout.sh"'
            }
            env.GIT_COMMIT = readFile("${env.CI_STATE}/commit-sha").trim()
            sh 'bash "$CI_SCRIPTS/verify.sh"'
          }
        }
      }
    }
    stage('Build') {
      steps {
        script {
          runStage('Build') { sh 'bash "$CI_SCRIPTS/build.sh"' }
        }
      }
    }
    stage('Lint') {
      steps {
        script {
          runStage('Lint') { sh 'bash "$CI_SCRIPTS/lint.sh"' }
        }
      }
    }
    stage('Test') {
      steps {
        script {
          runStage('Test') { sh 'bash "$CI_SCRIPTS/test.sh"' }
        }
      }
    }
    stage('Push Image') {
      steps {
        script {
          runStage('Push Image') {
            // gscode-registry-login은 ECR이 아닌 레지스트리(로컬 Harbor)의 계정입니다. 운영(ECR)에서는 비어 있습니다.
            withCredentials([
              usernamePassword(credentialsId: 'gscode-ecr-push', usernameVariable: 'AWS_ACCESS_KEY_ID', passwordVariable: 'AWS_SECRET_ACCESS_KEY'),
              usernamePassword(credentialsId: 'gscode-registry-login', usernameVariable: 'IMAGE_REGISTRY_USERNAME', passwordVariable: 'IMAGE_REGISTRY_PASSWORD'),
            ]) {
              sh 'bash "$CI_SCRIPTS/push.sh"'
            }
            env.IMAGE_NAME = readFile("${env.CI_STATE}/image-name").trim()
          }
        }
      }
    }
    stage('Security Scan') {
      steps {
        script {
          runStage('Security Scan') {
            // 올린 이미지를 레지스트리에서 받아 검사하므로 Push Image와 같은 읽기 자격 증명을 씁니다.
            withCredentials([
              usernamePassword(credentialsId: 'gscode-ecr-push', usernameVariable: 'AWS_ACCESS_KEY_ID', passwordVariable: 'AWS_SECRET_ACCESS_KEY'),
              usernamePassword(credentialsId: 'gscode-registry-login', usernameVariable: 'IMAGE_REGISTRY_USERNAME', passwordVariable: 'IMAGE_REGISTRY_PASSWORD'),
            ]) {
              sh 'bash "$CI_SCRIPTS/security-scan.sh"'
            }
          }
        }
      }
    }
  }
  post {
    always {
      reportResult()
    }
    // 중단되어도 이 빌드의 컨테이너와 볼륨을 지웁니다.
    cleanup {
      sh 'bash "$CI_SCRIPTS/cleanup.sh"'
    }
  }
}

// ECR 태그입니다. 배포 플랫폼이 실행한 빌드는 배포 ID, 화면에서 직접 실행한 빌드는 빌드 번호를 씁니다.
def imageTag() {
  def requestId = params.REQUEST_ID?.trim()
  if (!requestId) {
    return "build-${env.BUILD_NUMBER}"
  }
  // 배포 ID는 {프로젝트 ID}-{UUID 32자리}입니다. 태그와 볼륨 이름에 쓰므로 형식을 확인합니다.
  if (!(requestId ==~ /[0-9]+-[0-9a-f]{32}/)) {
    error("REQUEST_ID 형식이 올바르지 않습니다: ${requestId}")
  }
  return requestId
}

// 단계를 실행하고 결과와 소요 시간을 남깁니다. 중단(타임아웃, 사용자 중단)은 ABORTED로 남깁니다.
def runStage(String name, Closure body) {
  long startedAt = System.currentTimeMillis()
  try {
    body()
    stageResults << [name: name, status: 'SUCCESS', durationMs: System.currentTimeMillis() - startedAt]
  } catch (e) {
    def status = e instanceof org.jenkinsci.plugins.workflow.steps.FlowInterruptedException ? 'ABORTED' : 'FAILURE'
    stageResults << [name: name, status: status, durationMs: System.currentTimeMillis() - startedAt]
    throw e
  }
}

// 검사 스크립트가 Jenkins 전용 CI_STATE에 남긴 JSON Lines 파일을 읽습니다. 없으면 빈 목록입니다.
def readJsonLines(String path) {
  if (!fileExists(path)) {
    return []
  }
  return readFile(path).readLines().findAll { it.trim() }.collect { new groovy.json.JsonSlurperClassic().parseText(it) }
}

// 결과를 첨부 파일로 남기고, 배포 플랫폼이 실행한 빌드(REQUEST_ID 있음)면 웹훅으로 보냅니다.
def reportResult() {
  def ran = stageResults.collect { it.name }
  def stages = stageResults + PIPELINE_STAGES.findAll { !ran.contains(it) }.collect { [name: it, status: 'NOT_RUN', durationMs: null] }
  def failures = readJsonLines("${env.CI_STATE}/failures.jsonl")
  def warnings = readJsonLines("${env.CI_STATE}/warnings.jsonl")
  def result = [
    requestId  : params.REQUEST_ID?.trim() ?: null,
    projectId  : params.PROJECT_ID?.trim() ? params.PROJECT_ID.toLong() : null,
    requesterId: params.REQUESTER_ID?.trim() ? params.REQUESTER_ID.toLong() : null,
    result     : currentBuild.currentResult,
    buildNumber: currentBuild.number,
    buildUrl   : env.BUILD_URL,
    durationMs : System.currentTimeMillis() - currentBuild.startTimeInMillis,
    gitRef     : params.GIT_REF,
    // 받은 커밋입니다. Verify 단계에서 소스를 받지 못했으면 null입니다.
    commitSha  : env.GIT_COMMIT ?: null,
    // digest로 고정한 산출물 참조({레지스트리}/apps/{앱 Job}@sha256:…)입니다. Push Image 단계까지 가지 못했으면 null입니다.
    imageName  : env.IMAGE_NAME ?: null,
    stages     : stages,
    // 검사 스크립트가 Jenkins 전용 CI_STATE에 남긴 구조화 결과만 읽습니다. 사용자 빌드 볼륨은 읽지 않습니다.
    failures   : failures ?: stageResults.findAll { it.status in ['FAILURE', 'ABORTED'] }.collect {
          [ruleId: null, title: "${it.name} 단계 실패", location: null, detail: null, secretExposed: false]
        },
    // 빌드를 막지 않은 경고(Lint 경고, MEDIUM 이하 취약점 등)입니다. 항목은 failures와 같은 모양이고 MAX_WARNINGS건까지만 남깁니다.
    warnings   : warnings.size() > MAX_WARNINGS ? warnings.subList(0, MAX_WARNINGS) : warnings,
    warningCount: warnings.size(),
  ]
  writeFile(file: 'pipeline-result.json', text: groovy.json.JsonOutput.toJson(result))
  archiveArtifacts(artifacts: 'pipeline-result.json')

  if (!result.requestId) {
    echo '[webhook] REQUEST_ID가 없어 배포 플랫폼에 알리지 않습니다.'
    return
  }
  // 토큰이 Groovy 문자열에 섞여 로그에 남지 않도록 셸 변수로만 씁니다.
  // 빌드 로그는 사용자에게 보여 주므로 명령(set +x)과 curl 오류 메시지(-s)에 웹훅 주소가 찍히지 않게 합니다.
  // 플랫폼이 재시작하는 동안에도 받을 수 있게 10초 간격으로 여섯 번 다시 보내고, 그래도 실패하면 빌드를 실패로 끝냅니다.
  withCredentials([string(credentialsId: 'gscode-platform-webhook-token', variable: 'WEBHOOK_TOKEN')]) {
    sh '''
      set +x
      echo "[webhook] 배포 플랫폼에 결과를 보냅니다."
      curl -s -o /dev/null --fail --retry 6 --retry-delay 10 --retry-all-errors --max-time 10 \
        -H "Content-Type: application/json" \
        -H "X-GSCode-Webhook-Token: $WEBHOOK_TOKEN" \
        --data @pipeline-result.json \
        "$PLATFORM_WEBHOOK_URL" \
        || { echo "[webhook] 배포 플랫폼에 결과를 알리지 못했습니다."; exit 1; }
    '''
  }
}
