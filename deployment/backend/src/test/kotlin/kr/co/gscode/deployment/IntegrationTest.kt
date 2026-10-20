package kr.co.gscode.deployment

import kr.co.gscode.deployment.gitlab.FakeGitLabConfiguration
import kr.co.gscode.deployment.jenkins.FakeJenkinsConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import

/**
 * 통합 테스트 설정입니다. 모든 통합 테스트가 같은 설정을 써서 Spring 컨텍스트와 PostgreSQL 컨테이너를 함께 씁니다.
 * 인증은 테스트용 키로 만든 플랫폼 JWT([kr.co.gscode.common.auth.TestPlatformJwts])로 하고, GitLab과 Jenkins는 실제로 호출하지 않고 [kr.co.gscode.deployment.gitlab.FakeGitLabClient], [kr.co.gscode.deployment.jenkins.FakeJenkinsClient]로 바꿉니다.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration::class, TestJwtConfiguration::class, FakeGitLabConfiguration::class, FakeJenkinsConfiguration::class)
annotation class IntegrationTest
