// 배포 플랫폼이 실행하는 표준 파이프라인의 더미 버전입니다.
// 단계 순서만 흉내 내고 실제 검사·빌드·이미지 Push는 하지 않습니다(표준 파이프라인은 S15P31A406-52).
// 끝나면 결과와 관계없이 배포 플랫폼 웹훅(HOOK-01)으로 결과를 보냅니다.
pipeline {
  agent any
  options {
    timeout(time: 30, unit: 'MINUTES')
  }
  stages {
    stage('Check') {
      steps { dummyStage('Check') }
    }
    stage('Build') {
      steps { dummyStage('Build') }
    }
    stage('Test') {
      steps { dummyStage('Test') }
    }
    stage('Push Image') {
      steps { dummyStage('Push Image') }
    }
    stage('Deploy Dev') {
      steps { dummyStage('Deploy Dev') }
    }
  }
  post {
    always {
      notifyPlatform()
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

// 배포 플랫폼이 실행하지 않은 빌드(REQUEST_ID 없음)는 알리지 않습니다.
def notifyPlatform() {
  if (!params.REQUEST_ID?.trim()) {
    echo '[webhook] REQUEST_ID가 없어 배포 플랫폼에 알리지 않습니다.'
    return
  }
  def payload = groovy.json.JsonOutput.toJson([
    requestId  : params.REQUEST_ID,
    projectId  : params.PROJECT_ID.toLong(),
    result     : currentBuild.currentResult,
    buildNumber: currentBuild.number,
    buildUrl   : env.BUILD_URL,
    durationMs : System.currentTimeMillis() - currentBuild.startTimeInMillis,
  ])
  writeFile(file: 'platform-webhook.json', text: payload)
  // 토큰이 Groovy 문자열에 섞여 로그에 남지 않도록 셸 변수로만 씁니다.
  withCredentials([string(credentialsId: 'gscode-platform-webhook-token', variable: 'WEBHOOK_TOKEN')]) {
    sh '''
      curl -sS --fail-with-body --retry 3 --retry-all-errors --max-time 10 \
        -H "Content-Type: application/json" \
        -H "X-GSCode-Webhook-Token: $WEBHOOK_TOKEN" \
        --data @platform-webhook.json \
        "$PLATFORM_WEBHOOK_URL"
    '''
  }
}
