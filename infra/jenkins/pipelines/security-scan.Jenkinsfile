// 공개 요청 보안 검사 Job(gscode-security-scan)입니다(S15P31A406-76, ADR 0047 결정 2).
// 배포 플랫폼이 공개 요청(DEP-02)을 저장한 뒤 실행합니다. 공개할 산출물과 그 커밋의 의존성 잠금 파일을 Trivy로 검사해
// 보안 검사 웹훅(HOOK-05)으로 보냅니다. 실제 동작은 ci/publish-scan.sh에 있습니다.
// 공개 요청을 막지 않고 결과만 보냅니다. 어떤 이유로 끝나든(실패·중단·시간 초과) 결과를 보내지 못했으면 post에서 ERROR를 보냅니다.
// 결과가 오지 않으면 공개 요청이 「검사 중」으로 남아 승인자가 「보안 검사 다시 하기」를 해야 하기 때문입니다.
pipeline {
  agent any
  options {
    timeout(time: 20, unit: 'MINUTES')
  }
  environment {
    CI_SCRIPTS = '/opt/gscode/ci'
    // 앱 Job과 같은 ci 스크립트(checkout.sh, Trivy 공통 함수)를 쓰므로 같은 이름의 값을 둡니다. 빌드 볼륨은 만들지 않습니다.
    CI_APP_JOB = 'gscode-security-scan'
    CI_BUILD_NAME = "gscode-security-scan-${env.BUILD_NUMBER}"
    CI_STATE = "${env.WORKSPACE}/.gscode/${env.BUILD_NUMBER}"
  }
  stages {
    stage('Scan') {
      steps {
        // 토큰이 Groovy 문자열에 섞여 로그에 남지 않도록 셸 변수로만 씁니다.
        withCredentials([
          string(credentialsId: 'gscode-platform-webhook-token', variable: 'WEBHOOK_TOKEN'),
          string(credentialsId: 'gscode-gitlab-clone-token', variable: 'GITLAB_TOKEN'),
          usernamePassword(credentialsId: 'gscode-ecr-push', usernameVariable: 'AWS_ACCESS_KEY_ID', passwordVariable: 'AWS_SECRET_ACCESS_KEY'),
          usernamePassword(credentialsId: 'gscode-registry-login', usernameVariable: 'IMAGE_REGISTRY_USERNAME', passwordVariable: 'IMAGE_REGISTRY_PASSWORD'),
        ]) {
          sh 'bash "$CI_SCRIPTS/publish-scan.sh"'
        }
      }
    }
  }
  post {
    always {
      // 이미 보냈으면 아무것도 하지 않습니다. 만든 결과가 있으면 그 결과를, 없으면 ERROR를 보냅니다.
      withCredentials([string(credentialsId: 'gscode-platform-webhook-token', variable: 'WEBHOOK_TOKEN')]) {
        sh 'bash "$CI_SCRIPTS/publish-scan.sh" error "보안 검사가 끝나기 전에 중단되었습니다. 시간 초과나 Jenkins 재시작일 수 있습니다."'
      }
    }
    // 중단되어도 이 빌드의 컨테이너와 상태 폴더를 지웁니다.
    cleanup {
      sh 'bash "$CI_SCRIPTS/cleanup.sh"'
    }
  }
}
