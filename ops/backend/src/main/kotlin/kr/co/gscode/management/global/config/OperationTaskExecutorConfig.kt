package kr.co.gscode.management.global.config

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor

/**
 * 작업 실행기(`OperationExecutor`)가 중지·재시작·폐기·복구 단계를 실행하는 전용 스레드 풀입니다(기능 명세서 0.7).
 *
 * 외부 알림 발송은 Spring Boot의 `applicationTaskExecutor`를 쓰고, 웹훅이 실패하면 재시도를 기다리는 동안 스레드를 붙잡습니다.
 * 같은 풀을 쓰면 알림이 몰릴 때 작업 단계가 큐에서 밀려 재시작이 기한을 넘길 수 있어 작업 실행만 이 풀로 나눕니다.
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
