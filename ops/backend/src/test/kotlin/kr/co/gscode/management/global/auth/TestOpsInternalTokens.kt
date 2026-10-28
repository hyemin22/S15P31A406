package kr.co.gscode.management.global.auth

import kr.co.gscode.common.auth.InstrumentationJwt
import kr.co.gscode.common.auth.InstrumentationPurpose
import kr.co.gscode.common.auth.PlatformClaims
import kr.co.gscode.common.auth.TestPlatformJwts
import org.springframework.security.oauth2.jwt.JwtClaimsSet
import java.time.Duration

/**
 * 인증 서버가 발급할 배포 플랫폼 내부 호출 토큰(용도 `DEPLOYMENT_OPS_INTERNAL`, ADR 0036)과 같은 모양의 테스트 토큰입니다. 서명 키는 [TestPlatformJwts]와 같습니다.
 * [customize]로 클레임을 바꿔 잘못된 토큰도 만듭니다.
 */
object TestOpsInternalTokens {
    /** 통합 테스트가 등록 토큰(`gscode.internal-api.deployment-token`)으로 넣는 토큰입니다. */
    val registered: String by lazy { token() }

    private val purpose = InstrumentationPurpose.DEPLOYMENT_OPS_INTERNAL

    fun token(customize: JwtClaimsSet.Builder.() -> Unit = {}): String =
        TestPlatformJwts.accessToken(0, expiresIn = Duration.ofHours(1)) {
            subject(purpose.subject)
            audience(listOf(purpose.audience))
            claim(PlatformClaims.TOKEN_USE, InstrumentationJwt.TOKEN_USE)
            claim("scope", purpose.scope)
            claims {
                it.remove(PlatformClaims.SESSION_ID)
                it.remove(PlatformClaims.ROLES)
            }
            customize()
        }
}
