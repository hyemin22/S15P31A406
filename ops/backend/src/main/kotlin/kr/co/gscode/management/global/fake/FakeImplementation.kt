package kr.co.gscode.management.global.fake

/**
 * 실제 연동이 생기기 전까지 쓰는 가짜 구현에 붙입니다. 가짜는 외부 시스템을 바꾸지 않고 성공한 것처럼 동작하므로,
 * 배포 환경에서 모르고 켜지지 않게 [FakeImplementationGuard]가 기동할 때 확인합니다. 실제 구현을 만들면 가짜와 함께 지웁니다.
 *
 * @property replacement 실제 구현을 만들 작업(Jira, 명세 미결 번호 등)
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class FakeImplementation(
    val replacement: String,
)
