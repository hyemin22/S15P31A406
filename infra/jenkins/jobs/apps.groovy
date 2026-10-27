// 앱 Job을 담는 폴더(apps)와, 배포 플랫폼이 부르는 입구 Job(gscode-dispatch)입니다.
// 배포 플랫폼은 Job을 만들 권한 없이 입구 Job만 실행합니다. 입구 Job이 앱 Job(jobs/app_job.groovy)을 만들거나 갱신한 뒤 실행합니다.
// 파라미터 이름은 deployment/backend의 RestJenkinsClient와 맞춥니다.
folder('apps') {
  description('앱마다 하나씩 두는 파이프라인 Job입니다. 입구 Job(gscode-dispatch)이 만들고 갱신하므로 화면에서 고치지 않습니다.')
}

pipelineJob('gscode-dispatch') {
  description('배포 플랫폼이 실행하는 입구 Job입니다. 앱 Job(apps/APP_JOB)을 지금 Jenkinsfile로 만들거나 갱신하고 실행합니다.')
  logRotator {
    daysToKeep(7)
  }
  parameters {
    stringParam('POLICY_REF', '', '배포 요청 시점의 규칙 묶음 버전. 앱 Job에 그대로 넘깁니다.')
    stringParam('CHECK_REF', '', '그 규칙 묶음을 판정할 검사 버전. 앱 Job에 그대로 넘깁니다. 비우면 POLICY_REF를 씁니다.')
    stringParam('APP_JOB', '', '앱 Job 이름(apps 폴더 안). 배포 플랫폼이 도메인과 프로젝트 ID로 만듭니다.')
    stringParam('REQUEST_ID', '', '배포 플랫폼이 만든 배포 ID입니다. 앱 Job과 웹훅으로 그대로 넘깁니다.')
    stringParam('PROJECT_ID', '', '프로젝트(앱) ID')
    stringParam('REQUESTER_ID', '', '배포를 요청한 회원 ID')
    stringParam('REPO_URL', '', 'GitLab 저장소 Clone 주소')
    stringParam('GIT_REF', '', '빌드할 브랜치 또는 커밋')
    stringParam('APP_TYPE', '', '플랫폼에 등록된 앱 타입(STATIC_WEBSITE, FE_BE, FE_BE_DB)')
  }
  definition {
    cps {
      script(new File('/opt/gscode/pipelines/dispatch.Jenkinsfile').getText('UTF-8'))
      sandbox()
    }
  }
}
