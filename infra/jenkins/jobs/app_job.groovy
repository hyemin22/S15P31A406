// 앱 Job(apps/APP_JOB) 정의입니다. 입구 Job(pipelines/dispatch.Jenkinsfile)이 jobDsl 단계로 배포할 때마다 적용합니다.
// 그래서 앱 Job은 늘 이미지에 들어 있는 지금 Jenkinsfile을 씁니다. APP_JOB은 입구 Job이 형식을 확인한 뒤 넘깁니다.
pipelineJob("apps/${APP_JOB}") {
  description('배포 플랫폼이 실행하는 앱의 표준 파이프라인입니다(Verify → Build → Test → Push Image).')
  logRotator {
    daysToKeep(90)
  }
  properties {
    // 같은 앱의 배포는 하나씩 차례로 실행합니다.
    disableConcurrentBuilds()
  }
  parameters {
    stringParam('POLICY_REF', '', '플랫폼이 고정한 규칙 묶음 버전. 결과의 policyRef로 남깁니다.')
    stringParam('CHECK_REF', '', '검사 구현을 고를 검사 버전. 지원하는 버전의 검사 구현만 실행합니다. 비우면 POLICY_REF를 씁니다.')
    stringParam('CHECKED_RULES', '', '실제로 검사할 규칙(쉼표로 구분, 모두 끄면 none). 관리자가 끈 규칙은 검사하지 않습니다. 비우면 검사 버전의 규칙을 모두 검사합니다(이전 배포 플랫폼).')
    stringParam('REQUEST_ID', '', '배포 플랫폼이 만든 배포 ID입니다. 웹훅으로 그대로 돌려줍니다.')
    stringParam('PROJECT_ID', '', '프로젝트(앱) ID')
    stringParam('REQUESTER_ID', '', '배포를 요청한 회원 ID')
    stringParam('REPO_URL', '', 'GitLab 저장소 Clone 주소')
    stringParam('GIT_REF', '', '빌드할 브랜치 또는 커밋')
    stringParam('APP_TYPE', '', '플랫폼에 등록된 앱 타입(STATIC_WEBSITE, FE_BE, FE_BE_DB). 비우면 gscode.yaml의 type을 따릅니다.')
  }
  definition {
    cps {
      script(new File('/opt/gscode/pipelines/gscode-pipeline.Jenkinsfile').getText('UTF-8'))
      sandbox()
    }
  }
}
