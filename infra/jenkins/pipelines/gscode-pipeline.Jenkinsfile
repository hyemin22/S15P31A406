// 앱 Job(apps/<도메인>-<프로젝트 ID>)이 모두 함께 쓰는 표준 파이프라인의 더미 버전입니다.
// 단계 순서만 흉내 내고 실제 검증·빌드·이미지 Push는 하지 않습니다(표준 파이프라인은 S15P31A406-52).
// 끝나면 결과와 관계없이 단계별 결과를 빌드 첨부 파일(pipeline-result.json)로 남기고, 같은 내용을 배포 플랫폼 웹훅(HOOK-01)으로 보냅니다.
// 배포 플랫폼은 진행 상황(DEP-06)을 이 첨부 파일에서 읽으므로, 필드를 바꾸면 deployment/backend의 PipelineResult도 함께 고칩니다.

// 아래 stage 이름과 같은 순서로 둡니다. 실패로 실행하지 못한 단계는 NOT_RUN으로 남깁니다.
PIPELINE_STAGES = ['Verify', 'Build', 'Test', 'Push Image', 'Deploy Dev']
stageResults = []

pipeline {
  agent any
  options {
    timeout(time: 30, unit: 'MINUTES')
  }
  stages {
    stage('Verify') {
      steps { runStage('Verify') { dummyStage('Verify') } }
    }
    stage('Build') {
      steps { runStage('Build') { dummyStage('Build') } }
    }
    stage('Test') {
      steps { runStage('Test') { dummyStage('Test') } }
    }
    stage('Push Image') {
      steps {
        script {
          runStage('Push Image') {
            dummyStage('Push Image')
            // 더미 이미지 이름입니다. 실제 ECR 저장소와 태그 규칙은 S15P31A406-52에서 정합니다.
            env.IMAGE_NAME = "dummy/${env.JOB_BASE_NAME}:${env.BUILD_NUMBER}"
          }
        }
      }
    }
    stage('Deploy Dev') {
      steps { runStage('Deploy Dev') { dummyStage('Deploy Dev') } }
    }
  }
  post {
    always {
      reportResult()
    }
  }
}

def dummyStage(String name) {
  echo "[dummy] ${name}: ${params.REPO_URL} @ ${params.GIT_REF}"
  sleep(time: 1, unit: 'SECONDS')
  if (params.FAIL_AT_STAGE == name) {
    error("[dummy] FAIL_AT_STAGE=${name} 이므로 이 단계를 실패로 끝냅니다.")
  }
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

// 결과를 첨부 파일로 남기고, 배포 플랫폼이 실행한 빌드(REQUEST_ID 있음)면 웹훅으로 보냅니다.
def reportResult() {
  def ran = stageResults.collect { it.name }
  def stages = stageResults + PIPELINE_STAGES.findAll { !ran.contains(it) }.collect { [name: it, status: 'NOT_RUN', durationMs: null] }
  def result = [
    requestId  : params.REQUEST_ID?.trim() ?: null,
    projectId  : params.PROJECT_ID?.trim() ? params.PROJECT_ID.toLong() : null,
    requesterId: params.REQUESTER_ID?.trim() ? params.REQUESTER_ID.toLong() : null,
    result     : currentBuild.currentResult,
    buildNumber: currentBuild.number,
    buildUrl   : env.BUILD_URL,
    durationMs : System.currentTimeMillis() - currentBuild.startTimeInMillis,
    gitRef     : params.GIT_REF,
    // 더미는 저장소를 받지 않으므로 커밋이 없습니다. 실제 Checkout은 S15P31A406-52에서 넣습니다.
    commitSha  : env.GIT_COMMIT ?: null,
    imageName  : env.IMAGE_NAME ?: null,
    stages     : stages,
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
