package kr.co.gscode.deployment

import kr.co.gscode.deployment.global.auth.DeploymentInternalSecurityTest

/** 통합 테스트가 운영 관리 내부 호출(`/internal` 아래 API)에 쓰는 서비스 토큰입니다. 설정에 등록한 값과 요청에 붙이는 값이 같아야 합니다. */
object TestInternalTokens {
    val ops: String by lazy { DeploymentInternalSecurityTest.serviceToken() }
}
