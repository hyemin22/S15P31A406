// 배포 플랫폼이 Jenkins API(buildWithParameters)로 실행하는 파이프라인 Job입니다.
// 파라미터 이름은 deployment/backend의 RestJenkinsClient와 맞춥니다.
pipelineJob('gscode-pipeline') {
  description('배포 플랫폼이 실행하는 CI/CD 파이프라인입니다. 지금은 단계만 흉내 내는 더미입니다.')
  logRotator {
    daysToKeep(90)
  }
  parameters {
    stringParam('REQUEST_ID', '', '배포 플랫폼이 만든 실행 ID입니다. 웹훅으로 그대로 돌려줍니다.')
    stringParam('PROJECT_ID', '', '프로젝트(앱) ID')
    stringParam('REPO_URL', '', 'GitLab 저장소 Clone 주소')
    stringParam('GIT_REF', '', '빌드할 브랜치 또는 커밋')
    stringParam('FAIL_AT_STAGE', '', '확인용: 이 이름의 단계를 실패로 끝냅니다. 비우면 모든 단계가 성공합니다.')
  }
  definition {
    cps {
      script(new File('/opt/gscode/pipelines/gscode-pipeline.Jenkinsfile').getText('UTF-8'))
      sandbox()
    }
  }
}
