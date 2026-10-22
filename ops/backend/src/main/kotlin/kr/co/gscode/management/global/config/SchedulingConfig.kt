package kr.co.gscode.management.global.config

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.EnableScheduling
import java.time.Clock
import java.time.ZoneId

/** 주기 실행(`@Scheduled`)을 켜고, 날짜 판단에 쓰는 KST 시계를 둡니다(기능 명세서 0.5). KST 오늘은 `LocalDate.now(clock)`입니다. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
class SchedulingConfig {
    @Bean
    fun clock(): Clock = Clock.system(ZoneId.of("Asia/Seoul"))
}
