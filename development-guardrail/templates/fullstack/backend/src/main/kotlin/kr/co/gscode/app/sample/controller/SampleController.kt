package kr.co.gscode.app.sample.controller

import kr.co.gscode.app.global.dto.ApiResponse
import kr.co.gscode.app.sample.dto.SampleResponse
import kr.co.gscode.app.sample.service.SampleService
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1/samples")
class SampleController(
    private val sampleService: SampleService,
) {
    @GetMapping
    fun getSamples(): ApiResponse<List<SampleResponse>> = ApiResponse(sampleService.getSamples())
}
