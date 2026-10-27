package kr.co.gscode.auth.appaccess.config

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor

@Configuration(proxyBeanMethods = false)
class AppDailyAccessConfiguration {
    @Bean
    fun appAccessRecordExecutor() =
        ThreadPoolTaskExecutor().apply {
            corePoolSize = 1
            maxPoolSize = 1
            queueCapacity = 256
            setThreadNamePrefix("app-access-record-")
            setWaitForTasksToCompleteOnShutdown(true)
            setAwaitTerminationSeconds(5)
            // 큐가 차면 거절하고 호출한 인증 스레드에서는 DB 작업을 수행하지 않습니다.
            setRejectedExecutionHandler(
                java.util.concurrent.ThreadPoolExecutor
                    .AbortPolicy(),
            )
        }
}
