package kr.co.gscode.auth.user.service

class UserException(
    val status: Int,
    val code: String,
    override val message: String,
    val field: String? = null,
) : RuntimeException(message)
