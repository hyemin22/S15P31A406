// 배포 플랫폼이 실행하는 입구 Job(gscode-dispatch)입니다.
// 앱 Job(apps/APP_JOB)을 지금 Jenkinsfile로 만들거나 갱신하고, 받은 파라미터로 실행한 뒤 바로 끝납니다(앱 빌드를 기다리지 않음).
// 배포 플랫폼은 Job을 만들거나 고칠 권한 없이 이 Job만 실행합니다.
pipeline {
  agent any
  options {
    timeout(time: 5, unit: 'MINUTES')
  }
  stages {
    stage('Prepare App Job') {
      steps {
        script {
          // Job 경로에 끼워 넣으므로 영문 소문자, 숫자, 하이픈만 받습니다.
          if (!(params.APP_JOB ==~ /[a-z0-9][a-z0-9-]{0,62}/)) {
            error("APP_JOB 형식이 올바르지 않습니다: ${params.APP_JOB}")
          }
        }
        jobDsl(
          scriptText: readFile('/opt/gscode/jobs/app_job.groovy'),
          additionalParameters: [APP_JOB: params.APP_JOB],
          removedJobAction: 'IGNORE',
          removedViewAction: 'IGNORE',
        )
      }
    }
    stage('Start App Job') {
      steps {
        build(
          job: "apps/${params.APP_JOB}",
          wait: false,
          quietPeriod: 0,
          parameters: ['REQUEST_ID', 'PROJECT_ID', 'REQUESTER_ID', 'REPO_URL', 'GIT_REF', 'APP_TYPE', 'POLICY_REF', 'CHECK_REF', 'CHECKED_RULES'].collect {
            string(name: it, value: params[it] ?: '')
          },
        )
      }
    }
  }
}
