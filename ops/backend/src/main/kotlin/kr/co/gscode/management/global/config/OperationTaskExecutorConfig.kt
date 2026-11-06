package kr.co.gscode.management.global.config

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor

/**
 * 작업 실행기(`OperationExecutor`)가 중지·재시작·폐기·복구 단계를 실행하는 전용 스레드 풀입니다(기능 명세서 0.7).
 *
 * 외부 알림 발송은 Spring Boot의 `applicationTaskExecutor`를 씁니다. 재시도는 기다리지 않고 예약하지만(S15P31A406-527) 웹훅 한 번 보내는 데
 * 수 초씩 걸릴 수 있어, 알림이 몰릴 때 작업 단계가 큐에서 밀려 재시작이 기한을 넘기지 않도록 작업 실행만 이 풀로 나눕니다.
 * 이 빈이 생기면 Spring Boot가 기본 실행기를 만들지 않으므로 `spring.task.execution.mode=force`를 함께 둡니다(application.properties).
 */
@Configuration(proxyBeanMethods = false)
class OperationTaskExecutorConfig {
    @Bean(OPERATION_TASK_EXECUTOR)
    fun operationTaskExecutor(): ThreadPoolTaskExecutor =
        ThreadPoolTaskExecutor().apply {
            corePoolSize = POOL_SIZE
            maxPoolSize = POOL_SIZE
            setThreadNamePrefix("operation-")
        }

    companion object {
        const val OPERATION_TASK_EXECUTOR = "operationTaskExecutor"

        /** 동시에 실행하는 작업 단계 수. 폐기·복구의 pg_dump·pg_restore가 동시에 도는 수도 이 수로 제한됩니다. */
        private const val POOL_SIZE = 4
    }
}
