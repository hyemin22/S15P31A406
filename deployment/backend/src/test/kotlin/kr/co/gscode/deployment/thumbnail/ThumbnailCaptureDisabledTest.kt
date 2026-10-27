package kr.co.gscode.deployment.thumbnail

import kr.co.gscode.deployment.argocd.FakeArgoCdClient
import kr.co.gscode.deployment.global.config.ServiceAddressProperties
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.jenkins.FakeJenkinsClient
import kr.co.gscode.deployment.manifest.DeployManifestService
import kr.co.gscode.deployment.manifest.FakeDeployManifestStore
import kr.co.gscode.deployment.member.repository.MemberRepository
import kr.co.gscode.deployment.project.repository.AppRepository
import org.junit.jupiter.api.Test
import org.springframework.transaction.PlatformTransactionManager
import java.lang.reflect.Proxy
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** 촬영 비밀키가 없는 서버(통합 테스트 프로필과 다른 설정)에서 「자동으로 찍기」(PROJ-15)를 거절하는지 봅니다. */
class ThumbnailCaptureDisabledTest {
    @Test
    fun `촬영 비밀키가 없으면 앱을 읽거나 Jenkins를 부르지 않고 ERR-PROJ-11이다`() {
        val jenkins = FakeJenkinsClient()
        val service =
            ThumbnailCaptureService(
                unused<AppRepository>(),
                unused<MemberRepository>(),
                DeployManifestService(FakeDeployManifestStore(), FakeArgoCdClient()),
                jenkins,
                ServiceAddressProperties("gscode.co.kr"),
                ThumbnailCaptureProperties(key = ""),
                unused<PlatformTransactionManager>(),
            )
        try {
            val error = assertFailsWith<BusinessException> { service.captureNow(1, 1) }

            assertEquals(ErrorCode.THUMBNAIL_CAPTURE_DISABLED, error.errorCode)
            assertTrue(jenkins.captures.isEmpty())
        } finally {
            service.shutdown()
        }
    }

    private inline fun <reified T : Any> unused(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            error("부르면 안 됩니다: ${method.name}")
        } as T
}
