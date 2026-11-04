package kr.co.gscode.deployment

import kr.co.gscode.deployment.appenv.FakeAppEnvConfiguration
import kr.co.gscode.deployment.argocd.FakeArgoCdConfiguration
import kr.co.gscode.deployment.gitlab.FakeGitLabConfiguration
import kr.co.gscode.deployment.jenkins.FakeJenkinsConfiguration
import kr.co.gscode.deployment.manifest.FakeDeployManifestConfiguration
import kr.co.gscode.deployment.staticfile.FakeStaticFileConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import

/**
 * 통합 테스트 설정입니다. 모든 통합 테스트가 같은 설정을 써서 Spring 컨텍스트와 PostgreSQL 컨테이너를 함께 씁니다.
 * 인증은 테스트용 키로 만든 플랫폼 JWT([kr.co.gscode.common.auth.TestPlatformJwts])로 하고, GitLab과 Jenkins는 실제로 호출하지 않고 [kr.co.gscode.deployment.gitlab.FakeGitLabClient], [kr.co.gscode.deployment.jenkins.FakeJenkinsClient]로 바꿉니다.
 * 배포 정의 저장소와 Argo CD도 [kr.co.gscode.deployment.manifest.FakeDeployManifestStore], [kr.co.gscode.deployment.argocd.FakeArgoCdClient]로 바꾸며, 기본은 꺼져 있습니다.
 * 정적 앱 파일 저장소는 [kr.co.gscode.deployment.staticfile.FakeStaticFileStore], 썸네일 저장소는 [kr.co.gscode.deployment.thumbnail.FakeThumbnailStore],
 * 문의 첨부 저장소는 [kr.co.gscode.deployment.inquiry.FakeInquiryAttachmentStore],
 * 앱 환경 변수 저장소는 [kr.co.gscode.deployment.appenv.FakeAppEnvStore]로 바꿉니다.
 * 운영 관리 앱 로그(INT-06)는 [kr.co.gscode.deployment.applog.FakeAppLogClient]로, 운영 중지(INT-14)는 [kr.co.gscode.deployment.project.FakeOpsStopClient]로 바꿉니다.
 * 공개 승인 반영은 [kr.co.gscode.deployment.approval.InlineApprovalPublishConfiguration]으로 승인 요청 안에서 끝냅니다.
 * 거버넌스 RAG는 test 프로필에서 꺼 두고(켜는 테스트만 켬), 임베딩은 [kr.co.gscode.rag.FakeEmbeddingModel], 판정 LLM은 [kr.co.gscode.deployment.rag.FakePlanSecurityLlm]으로 바꿉니다.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@SpringBootTest
@AutoConfigureMockMvc
@Import(
    TestcontainersConfiguration::class,
    kr.co.gscode.deployment.appdb.FakeAppPurgeConfiguration::class,
    TestJwtConfiguration::class,
    FakeGitLabConfiguration::class,
    FakeJenkinsConfiguration::class,
    FakeDeployManifestConfiguration::class,
    FakeArgoCdConfiguration::class,
    FakeStaticFileConfiguration::class,
    kr.co.gscode.deployment.rules.FakeRuleConfiguration::class,
    kr.co.gscode.deployment.thumbnail.FakeThumbnailConfiguration::class,
    kr.co.gscode.deployment.inquiry.FakeInquiryAttachmentConfiguration::class,
    kr.co.gscode.deployment.applog.FakeAppLogConfiguration::class,
    kr.co.gscode.deployment.project.FakeOpsStopConfiguration::class,
    FakeAppEnvConfiguration::class,
    kr.co.gscode.deployment.rag.FakeRagConfiguration::class,
    kr.co.gscode.deployment.approval.InlineApprovalPublishConfiguration::class,
)
annotation class IntegrationTest
