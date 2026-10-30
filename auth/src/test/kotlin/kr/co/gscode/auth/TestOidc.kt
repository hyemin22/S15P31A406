package kr.co.gscode.auth

import com.nimbusds.jose.JOSEObjectType
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.PlainJWT
import com.nimbusds.jwt.SignedJWT
import com.sun.net.httpserver.HttpServer
import org.springframework.security.oauth2.client.registration.ClientRegistration
import org.springframework.security.oauth2.core.AuthorizationGrantType
import org.springframework.security.oauth2.core.ClientAuthenticationMethod
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64
import java.util.Date
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** 실제 코드 교환·JWKS 조회·JWT 검증을 실행하는 합성 서버입니다. 기업 인증 정보는 사용하지 않습니다. */
internal object TestOidc {
    /** 개발용 테넌트(entra-dev). 회사 테넌트는 [CORP_TENANT]입니다. */
    const val TENANT = "00000000-0000-4000-8000-000000000001"
    const val ISSUER = "https://login.microsoftonline.com/$TENANT/v2.0"
    const val CLIENT_ID = "00000000-0000-4000-8000-000000000002"
    const val CORP_TENANT = "00000000-0000-4000-8000-0000000000c1"
    const val CORP_ISSUER = "https://login.microsoftonline.com/$CORP_TENANT/v2.0"
    const val CORP_CLIENT_ID = "00000000-0000-4000-8000-0000000000c2"
    const val OID = "00000000-0000-4000-8000-00000000abc3"
    const val BASE_URL = "https://localhost"
    const val CALLBACK_PATH = "/login/oauth2/code/entra-dev"
    const val CORP_CALLBACK_PATH = "/login/oauth2/code/entra-corp"
    const val REDIRECT = BASE_URL + CALLBACK_PATH
    const val SECRET = "synthetic-client-secret"
    private val key = RSAKeyGenerator(2048).keyID("synthetic-oidc").generate()
    private val otherKey = RSAKeyGenerator(2048).keyID("untrusted").generate()
    private val codes = ConcurrentHashMap<String, Grant>()
    private val pool = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

    /** null이면 로그인을 시작한 등록 정보의 값을 씁니다. */
    data class Variant(
        val audience: String? = null,
        val issuer: String? = null,
        val tenant: String? = null,
        val expired: Boolean = false,
        val invalidSignature: Boolean = false,
        val unsigned: Boolean = false,
        val wrongNonce: Boolean = false,
        val missingClaim: String? = null,
        val displayName: String = "Synthetic User(TEST-001)/SSAFY 프로젝트",
    )

    private data class Grant(
        val request: OAuth2AuthorizationRequest,
        val variant: Variant,
    )

    init {
        server.executor = pool
        server.createContext("/jwks") { exchange ->
            val body = JWKSet(key.toPublicJWK()).toString().toByteArray(StandardCharsets.UTF_8)
            exchange.responseHeaders.set("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.createContext("/token") { exchange ->
            val parameters = exchange.requestBody.use { query(it.readAllBytes().toString(StandardCharsets.UTF_8)) }
            val grant = parameters["code"]?.let { codes.remove(it) }
            val verifier = parameters["code_verifier"].orEmpty()
            val challenge =
                Base64.getUrlEncoder().withoutPadding().encodeToString(
                    MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()),
                )
            val valid =
                exchange.requestMethod == "POST" &&
                    grant != null &&
                    parameters["client_id"] == grant.request.clientId &&
                    parameters["client_secret"] == SECRET &&
                    parameters["redirect_uri"] == grant.request.redirectUri &&
                    parameters["grant_type"] == "authorization_code" &&
                    grant.request.additionalParameters["code_challenge"] == challenge
            val body =
                if (valid) {
                    val token = idToken(requireNotNull(grant))
                    """{"access_token":"synthetic-access","token_type":"Bearer","expires_in":120,"id_token":"$token"}"""
                } else {
                    """{"error":"invalid_grant"}"""
                }.toByteArray(StandardCharsets.UTF_8)
            exchange.responseHeaders.set("Content-Type", "application/json")
            exchange.sendResponseHeaders(if (valid) 200 else 400, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        Runtime.getRuntime().addShutdownHook(
            Thread {
                server.stop(0)
                pool.shutdownNow()
            },
        )
    }

    fun registration(corp: Boolean = false): ClientRegistration {
        val origin = "http://127.0.0.1:${server.address.port}"
        val id = if (corp) "entra-corp" else "entra-dev"
        return ClientRegistration
            .withRegistrationId(id)
            .clientId(if (corp) CORP_CLIENT_ID else CLIENT_ID)
            .clientSecret(SECRET)
            .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_POST)
            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
            .redirectUri("$BASE_URL/login/oauth2/code/$id")
            .scope("openid", "profile", "email")
            .authorizationUri("$origin/authorize")
            .tokenUri("$origin/token")
            .jwkSetUri("$origin/jwks")
            .issuerUri(if (corp) CORP_ISSUER else ISSUER)
            .userNameAttributeName("sub")
            .build()
    }

    fun code(
        request: OAuth2AuthorizationRequest,
        variant: Variant = Variant(),
    ): String = UUID.randomUUID().toString().also { codes[it] = Grant(request, variant) }

    private fun idToken(grant: Grant): String {
        val now = Instant.now()
        val variant = grant.variant
        val corp = grant.request.clientId == CORP_CLIENT_ID
        val values =
            mutableMapOf<String, Any>(
                "tid" to (variant.tenant ?: if (corp) CORP_TENANT else TENANT),
                "oid" to OID,
                "name" to variant.displayName,
                "email" to "synthetic@example.invalid",
            )
        variant.missingClaim?.let { values.remove(it) }
        val builder =
            JWTClaimsSet
                .Builder()
                .issuer(variant.issuer ?: if (corp) CORP_ISSUER else ISSUER)
                .audience(variant.audience ?: grant.request.clientId)
                .subject("synthetic-pairwise-sub")
                .issueTime(Date.from(now.minusSeconds(120)))
                .expirationTime(Date.from(if (variant.expired) now.minusSeconds(600) else now.plusSeconds(120)))
                .claim("nonce", if (variant.wrongNonce) "wrong-nonce" else grant.request.additionalParameters["nonce"])
        values.forEach { (name, value) -> builder.claim(name, value) }
        if (variant.unsigned) return PlainJWT(builder.build()).serialize()
        val signingKey = if (variant.invalidSignature) otherKey else key
        return SignedJWT(
            JWSHeader
                .Builder(JWSAlgorithm.RS256)
                .type(JOSEObjectType.JWT)
                .keyID(signingKey.keyID)
                .build(),
            builder.build(),
        ).apply { sign(RSASSASigner(signingKey)) }
            .serialize()
    }

    fun query(value: String): Map<String, String> =
        value.split('&').filter { it.contains('=') }.associate {
            URLDecoder.decode(it.substringBefore('='), StandardCharsets.UTF_8) to
                URLDecoder.decode(it.substringAfter('='), StandardCharsets.UTF_8)
        }
}
