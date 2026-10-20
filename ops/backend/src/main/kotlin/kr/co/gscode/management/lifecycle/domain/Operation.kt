package kr.co.gscode.management.lifecycle.domain

/** 앱마다 한 번에 하나만 진행되는 비동기 작업(API 명세서 `Operation`). */
enum class Operation {
    STOP,
    RESTART,
    ARCHIVE,
    RESTORE,
    DISPOSE,
}

/** 작업 결과(API 명세서 `OperationStatus`). */
enum class OperationStatus {
    IN_PROGRESS,
    SUCCEEDED,
    FAILED,
}
