package kr.co.gscode.app.sample.service

import kr.co.gscode.app.sample.dto.SampleResponse
import org.springframework.stereotype.Service

@Service
class SampleService {
    // 템플릿이 동작하는지 확인하는 고정 데이터입니다. 실제 기능을 만들면 sample 패키지를 지웁니다.
    fun getSamples(): List<SampleResponse> =
        listOf(
            SampleResponse(sampleId = 1, name = "첫 번째 샘플", description = "백엔드에서 받은 데이터입니다."),
            SampleResponse(sampleId = 2, name = "두 번째 샘플", description = "/api/v1/samples 응답으로 그린 표입니다."),
        )
}
