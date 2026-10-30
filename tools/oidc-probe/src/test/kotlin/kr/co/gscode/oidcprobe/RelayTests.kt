package kr.co.gscode.oidcprobe

import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import kotlin.test.assertFailsWith

@SpringBootTest(properties = ["probe.mode=relay", "probe.auth-origin=https://localhost:8082"])
@AutoConfigureMockMvc
class RelayTests {
    @Autowired lateinit var mvc: MockMvc

    @MockitoBean lateinit var registrations: ClientRegistrationRepository

    @Test
    fun loginStartsOnTheHttpsHostThatOwnsTheSessionCookie() {
        mvc.get("/probe").andExpect {
            redirectedUrl("https://localhost:8082/oauth2/authorization/entra-corp")
        }
    }

    @Test
    fun forwardsOnlyCodeAndStateWithoutCookiesOrCaching() {
        mvc
            .get("/auth/callback") {
                param("state", "state+value")
                param("code", "code+/=&value")
                param("returnTo", "https://evil.example.invalid")
                param("session_state", "drop-this")
            }.andExpect {
                status { isFound() }
                redirectedUrl("https://localhost:8082/login/oauth2/code/entra-corp?state=state%2Bvalue&code=code%2B%2F%3D%26value")
                header { string("Cache-Control", "no-store") }
                header { string("Referrer-Policy", "no-referrer") }
                header { doesNotExist("Set-Cookie") }
            }
    }

    @Test
    fun errorsAreRelayedWithoutDescriptionsAndMalformedCallbacksAreRejected() {
        mvc.get("/auth/callback?state=s&error=access_denied&error_description=private").andExpect {
            redirectedUrl("https://localhost:8082/login/oauth2/code/entra-corp?state=s&error=access_denied")
        }
        for (query in listOf(
            "code=c",
            "state=s",
            "state=s&code=c&code=d",
            "state=s&state=t&code=c",
            "state=s&code=c&error=access_denied",
        )) {
            mvc.get("/auth/callback?$query").andExpect {
                status { isBadRequest() }
                header { doesNotExist("Location") }
            }
        }
    }

    @Test
    fun arbitraryRelayDestinationsAreRejected() {
        listOf("http://localhost:8082", "https://evil.example.invalid", "https://auth.gscode.localhost@evil.example.invalid")
            .forEach { origin -> assertFailsWith<IllegalArgumentException> { LocalCallbackRelay(origin) } }
    }
}
