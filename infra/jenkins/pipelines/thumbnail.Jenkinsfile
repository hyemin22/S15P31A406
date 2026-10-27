// 썸네일 촬영 Job(gscode-thumbnail)입니다(S15P31A406-261, ADR 0029).
// 배포 플랫폼이 확인용 배포의 Argo CD 반영을 확인한 뒤 실행합니다. 확인용 주소의 첫 화면을 Playwright 일회용 컨테이너로 찍어
// 썸네일 웹훅(HOOK-03)으로 올립니다. 실제 동작은 ci/thumbnail.sh에 있습니다.
// 찍지 못하면 이 Job만 UNSTABLE로 끝납니다. 앱 Job과 따로라 배포 결과·진행 상황(DEP-06)은 바뀌지 않습니다.
pipeline {
  agent any
  options {
    timeout(time: 5, unit: 'MINUTES')
  }
  environment {
    CI_SCRIPTS = '/opt/gscode/ci'
  }
  stages {
    stage('Capture') {
      steps {
        script {
          try {
            // 토큰이 Groovy 문자열에 섞여 로그에 남지 않도록 셸 변수(CAPTURE_TOKEN 파라미터, WEBHOOK_TOKEN)로만 씁니다.
            withCredentials([string(credentialsId: 'gscode-platform-webhook-token', variable: 'WEBHOOK_TOKEN')]) {
              sh 'bash "$CI_SCRIPTS/thumbnail.sh"'
            }
          } catch (org.jenkinsci.plugins.workflow.steps.FlowInterruptedException e) {
            throw e
          } catch (e) {
            unstable('[thumbnail] 썸네일을 찍지 못했습니다. 앱 배포 결과에는 영향이 없습니다.')
          }
        }
      }
    }
  }
}
