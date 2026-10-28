package kr.co.gscode.management

import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.common.rules.MemoryRuleStore
import kr.co.gscode.management.app.FakeDeploymentPlatform
import kr.co.gscode.management.global.auth.TestMetricsTargetsTokens
import kr.co.gscode.management.global.auth.TestOpsInternalTokens
import kr.co.gscode.management.global.leader.LeaderElection
import kr.co.gscode.management.metrics.FakeLoki
import kr.co.gscode.management.metrics.FakePrometheus
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.junit.jupiter.Testcontainers

/**
 * PostgreSQL이 필요한 통합 테스트의 공통 설정입니다. 모든 통합 테스트가 이 클래스를 상속해 같은 Spring 컨텍스트(같은 컨테이너)를 씁니다.
 * Docker가 없는 환경에서는 건너뛰고, CI에서는 Docker로 PostgreSQL 16을 띄워 실행합니다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration::class, OpsIntegrationTest.NotLeader::class, OpsIntegrationTest.MemoryRules::class)
@SpringBootTest
@AutoConfigureMockMvc
abstract class OpsIntegrationTest {
    /** 주기 실행(실행기·배치)이 테스트 데이터를 건드리지 않게 리더가 아닌 것으로 둡니다. 실행기를 검증하는 테스트는 실행기를 직접 만듭니다. */
    @TestConfiguration(proxyBeanMethods = false)
    class NotLeader {
        @Bean
        @Primary
        fun notLeader(): LeaderElection = LeaderElection { false }
    }

    /** 개발 규칙 저장소(S3) 대신 메모리 저장소를 씁니다. 규칙 관리 테스트가 묶음을 직접 넣고 확인합니다. */
    @TestConfiguration(proxyBeanMethods = false)
    class MemoryRules {
        @Bean
        @Primary
        fun memoryRuleStore() = MemoryRuleStore()
    }

    companion object {
        /**
         * 테스트용 RSA 키(실행할 때마다 새로 만든 키)로 플랫폼 JWT와 지표 수집 토큰을 검증하게 합니다.
         * 성능 지표와 5xx 건수는 가짜 Prometheus([FakePrometheus]), 오류 로그는 가짜 Loki([FakeLoki])에서 조회합니다.
         * 마지막 배포 시각과 리소스 상한은 가짜 배포 플랫폼([FakeDeploymentPlatform])에 묻습니다.
         */
        @JvmStatic
        @DynamicPropertySource
        fun platformJwt(registry: DynamicPropertyRegistry) {
            registry.add("gscode.auth.jwt.issuer") { TestPlatformJwts.ISSUER }
            registry.add("gscode.auth.jwt.audience") { TestPlatformJwts.AUDIENCE }
            registry.add("gscode.auth.jwt.public-key-location") { TestPlatformJwts.publicKeyLocation }
            registry.add("gscode.metrics.targets-token") { TestMetricsTargetsTokens.registered }
            registry.add("gscode.internal-api.deployment-token") { TestOpsInternalTokens.registered }
            registry.add("gscode.prometheus.url") { FakePrometheus.url }
            registry.add("gscode.loki.url") { FakeLoki.url }
            registry.add("gscode.deployment.url") { FakeDeploymentPlatform.url }
            registry.add("gscode.deployment.internal-token") { FakeDeploymentPlatform.TOKEN }
            // JWT를 검증하는 환경이라 가짜 구현(@FakeImplementation)을 명시해서 켭니다.
            registry.add("gscode.fakes.allowed") { "true" }
        }
    }
}
