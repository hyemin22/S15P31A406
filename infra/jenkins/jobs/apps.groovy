// 앱 Job을 담는 폴더(apps)와, 배포 플랫폼이 부르는 입구 Job(gscode-dispatch)·썸네일 촬영 Job(gscode-thumbnail)·공개 요청 보안 검사 Job(gscode-security-scan)입니다.
// 배포 플랫폼은 Job을 만들 권한 없이 입구 Job만 실행합니다. 입구 Job이 앱 Job(jobs/app_job.groovy)을 만들거나 갱신한 뒤 실행합니다.
// 파라미터 이름은 deployment/backend의 RestJenkinsClient와 맞춥니다.
folder('apps') {
  description('앱마다 하나씩 두는 파이프라인 Job입니다. 입구 Job(gscode-dispatch)이 만들고 갱신하므로 화면에서 고치지 않습니다.')
  // 배포 플랫폼은 앱 최종 삭제 때 이 폴더 안의 앱 Job만 지웁니다(INT-10). 나머지 권한은 전역 설정(casc/jenkins.yaml)을 그대로 받습니다.
  properties {
    authorizationMatrix {
      inheritanceStrategy {
        inheriting()
      }
      entries {
        user {
          name('gscode-platform')
          permissions(['Job/Delete'])
        }
      }
    }
  }
}

pipelineJob('gscode-dispatch') {
  description('배포 플랫폼이 실행하는 입구 Job입니다. 앱 Job(apps/APP_JOB)을 지금 Jenkinsfile로 만들거나 갱신하고 실행합니다.')
  logRotator {
    daysToKeep(7)
  }
  parameters {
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

// 확인용 배포가 끝난 앱의 첫 화면을 찍어 썸네일로 올리는 Job입니다(S15P31A406-261, ADR 0029).
// 배포 플랫폼이 Argo CD 반영을 확인한 뒤 실행합니다. 앱 Job과 따로라 촬영이 실패해도 배포 결과·진행 상황(DEP-06)에 영향이 없습니다.
pipelineJob('gscode-thumbnail') {
  description('배포 플랫폼이 실행하는 썸네일 촬영 Job입니다. 확인용 주소의 첫 화면을 Playwright로 찍어 배포 플랫폼에 올립니다.')
  logRotator {
    daysToKeep(7)
  }
  parameters {
    stringParam('PROJECT_ID', '', '프로젝트(앱) ID')
    stringParam('REQUEST_ID', '', '찍을 확인용 배포의 배포 ID. 결과와 함께 그대로 돌려줍니다.')
    stringParam('TARGET_URL', '', '확인용 주소(https://<도메인>.dev.<기본 도메인>/)')
  }
  // 촬영 토큰은 비밀번호 파라미터(코어)로 받아 화면·빌드 기록에 보이지 않게 합니다. 토큰은 그 앱의 확인용 호스트에서 10분만 쓸 수 있습니다.
  configure { project ->
    project / 'properties' / 'hudson.model.ParametersDefinitionProperty' / 'parameterDefinitions' << 'hudson.model.PasswordParameterDefinition' {
      name('CAPTURE_TOKEN')
      description('배포 플랫폼이 만든 촬영 토큰')
      defaultValue('')
    }
  }
  definition {
    cps {
      script(new File('/opt/gscode/pipelines/thumbnail.Jenkinsfile').getText('UTF-8'))
      sandbox()
    }
  }
}

// 공개 요청 때 공개할 산출물을 Trivy로 다시 검사하는 Job입니다(S15P31A406-76, ADR 0047 결정 2).
// 배포 플랫폼이 공개 요청(DEP-02)을 저장한 뒤 실행하고, 결과는 보안 검사 웹훅(HOOK-05)으로 받습니다. 공개 요청을 막지 않습니다.
pipelineJob('gscode-security-scan') {
  description('배포 플랫폼이 실행하는 공개 요청 보안 검사 Job입니다. 공개할 산출물과 의존성 잠금 파일을 Trivy로 검사해 배포 플랫폼에 보냅니다.')
  logRotator {
    daysToKeep(90)
  }
  parameters {
    stringParam('PUBLISH_REQUEST_ID', '', '공개 요청 ID. 결과와 함께 그대로 돌려줍니다.')
    stringParam('PROJECT_ID', '', '프로젝트(앱) ID')
    stringParam('SCAN_ID', '', '이 검사 실행의 ID(소문자 32자리 hex). 결과와 함께 그대로 돌려줍니다.')
    stringParam('IMAGE_NAME', '', '공개할 산출물 참조(digest 고정). 컨테이너 앱은 이미지, 정적 앱은 OCI 아티팩트')
    stringParam('APP_KIND', '', '산출물 종류(container, static)')
    stringParam('REPO_URL', '', '의존성 잠금 파일을 읽을 GitLab 저장소 Clone 주소')
    stringParam('GIT_REF', '', '공개할 커밋 SHA')
  }
  definition {
    cps {
      script(new File('/opt/gscode/pipelines/security-scan.Jenkinsfile').getText('UTF-8'))
      sandbox()
    }
  }
}
