package kr.co.gscode.auth

import org.w3c.dom.Element
import java.io.StringWriter
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.time.Instant
import java.util.Base64
import java.util.UUID
import javax.xml.XMLConstants
import javax.xml.crypto.dsig.CanonicalizationMethod
import javax.xml.crypto.dsig.DigestMethod
import javax.xml.crypto.dsig.SignatureMethod
import javax.xml.crypto.dsig.Transform
import javax.xml.crypto.dsig.XMLSignatureFactory
import javax.xml.crypto.dsig.dom.DOMSignContext
import javax.xml.crypto.dsig.spec.C14NMethodParameterSpec
import javax.xml.crypto.dsig.spec.TransformParameterSpec
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

// 합성 IdP의 키와 인증서는 매 테스트 실행 시 임시 생성하며 저장소에 넣지 않습니다.
internal object TestIdp {
    private val directory = Files.createTempDirectory("gscode-test-idp")
    private val password = UUID.randomUUID().toString()
    private val keyStorePath = directory.resolve("idp.p12")
    private val certificate: X509Certificate
    private val privateKey: PrivateKey
    val metadata: Path

    init {
        val executable = if (System.getProperty("os.name").startsWith("Windows")) "keytool.exe" else "keytool"
        val process =
            ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", executable).toString(),
                "-genkeypair",
                "-alias",
                "idp",
                "-keyalg",
                "RSA",
                "-keysize",
                "2048",
                "-sigalg",
                "SHA256withRSA",
                "-dname",
                "CN=Synthetic Test IdP",
                "-validity",
                "2",
                "-storetype",
                "PKCS12",
                "-keystore",
                keyStorePath.toString(),
                "-storepass",
                password,
                "-keypass",
                password,
                "-noprompt",
            ).redirectErrorStream(true).start()
        process.inputStream.readAllBytes()
        check(process.waitFor() == 0) { "테스트 키 생성 실패" }
        val store =
            KeyStore.getInstance("PKCS12").apply {
                Files.newInputStream(keyStorePath).use { load(it, password.toCharArray()) }
            }
        certificate = store.getCertificate("idp") as X509Certificate
        privateKey = store.getKey("idp", password.toCharArray()) as PrivateKey
        metadata = directory.resolve("metadata.xml")
        val cert = Base64.getEncoder().encodeToString(certificate.encoded)
        Files.writeString(
            metadata,
            """
            <md:EntityDescriptor xmlns:md="urn:oasis:names:tc:SAML:2.0:metadata" entityID="https://idp.example.invalid">
              <md:IDPSSODescriptor protocolSupportEnumeration="urn:oasis:names:tc:SAML:2.0:protocol" WantAuthnRequestsSigned="false">
                <md:KeyDescriptor use="signing"><ds:KeyInfo xmlns:ds="http://www.w3.org/2000/09/xmldsig#"><ds:X509Data><ds:X509Certificate>$cert</ds:X509Certificate></ds:X509Data></ds:KeyInfo></md:KeyDescriptor>
                <md:SingleSignOnService Binding="urn:oasis:names:tc:SAML:2.0:bindings:HTTP-Redirect" Location="https://idp.example.invalid/login"/>
              </md:IDPSSODescriptor>
            </md:EntityDescriptor>
            """.trimIndent(),
        )
        Runtime.getRuntime().addShutdownHook(
            Thread {
                Files.deleteIfExists(metadata)
                Files.deleteIfExists(keyStorePath)
                Files.deleteIfExists(directory)
            },
        )
    }

    fun response(
        requestId: String,
        signed: Boolean = true,
        audience: String = "test-sp",
        expired: Boolean = false,
        missingAttribute: Boolean = false,
        tampered: Boolean = false,
    ): String {
        val now = Instant.now()
        val expiry = if (expired) now.minusSeconds(600) else now.plusSeconds(120)
        val start = now.minusSeconds(1200)
        val id = "_" + UUID.randomUUID()
        val responseId = "_" + UUID.randomUUID()
        val employee =
            if (missingAttribute) {
                ""
            } else {
                """
                <saml:Attribute Name="employeeNo">
                  <saml:AttributeValue>synthetic-saml-001</saml:AttributeValue>
                </saml:Attribute>
                """.trimIndent()
            }
        val xml =
            """
            <samlp:Response xmlns:samlp="urn:oasis:names:tc:SAML:2.0:protocol" xmlns:saml="urn:oasis:names:tc:SAML:2.0:assertion"
              ID="$responseId" Version="2.0" IssueInstant="$now" Destination="https://localhost/api/v1/auth/sso/acs" InResponseTo="$requestId">
              <saml:Issuer>https://idp.example.invalid</saml:Issuer>
              <samlp:Status><samlp:StatusCode Value="urn:oasis:names:tc:SAML:2.0:status:Success"/></samlp:Status>
              <saml:Assertion ID="$id" Version="2.0" IssueInstant="$now">
                <saml:Issuer>https://idp.example.invalid</saml:Issuer>
                <saml:Subject>
                  <saml:NameID>synthetic-saml-subject</saml:NameID>
                  <saml:SubjectConfirmation Method="urn:oasis:names:tc:SAML:2.0:cm:bearer">
                    <saml:SubjectConfirmationData InResponseTo="$requestId" NotOnOrAfter="$expiry" Recipient="https://localhost/api/v1/auth/sso/acs"/>
                  </saml:SubjectConfirmation>
                </saml:Subject>
                <saml:Conditions NotBefore="$start" NotOnOrAfter="$expiry"><saml:AudienceRestriction><saml:Audience>$audience</saml:Audience></saml:AudienceRestriction></saml:Conditions>
                <saml:AuthnStatement AuthnInstant="$now" SessionIndex="_test"><saml:AuthnContext><saml:AuthnContextClassRef>urn:oasis:names:tc:SAML:2.0:ac:classes:PasswordProtectedTransport</saml:AuthnContextClassRef></saml:AuthnContext></saml:AuthnStatement>
                <saml:AttributeStatement>
                  <saml:Attribute Name="subject"><saml:AttributeValue>synthetic-saml-subject</saml:AttributeValue></saml:Attribute>
                  <saml:Attribute Name="displayName"><saml:AttributeValue>Synthetic User</saml:AttributeValue></saml:Attribute>
                  <saml:Attribute Name="email"><saml:AttributeValue>synthetic@example.invalid</saml:AttributeValue></saml:Attribute>
                  $employee
                </saml:AttributeStatement>
              </saml:Assertion>
            </samlp:Response>
            """.trimIndent()
        val factory =
            DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            }
        val document = factory.newDocumentBuilder().parse(xml.byteInputStream())
        if (signed) {
            val assertion = document.getElementsByTagNameNS("urn:oasis:names:tc:SAML:2.0:assertion", "Assertion").item(0) as Element
            assertion.setIdAttribute("ID", true)
            val signature = XMLSignatureFactory.getInstance("DOM")
            val reference =
                signature.newReference(
                    "#$id",
                    signature.newDigestMethod(DigestMethod.SHA256, null),
                    listOf(
                        signature.newTransform(Transform.ENVELOPED, null as TransformParameterSpec?),
                        signature.newTransform(CanonicalizationMethod.EXCLUSIVE, null as TransformParameterSpec?),
                    ),
                    null,
                    null,
                )
            val signedInfo =
                signature.newSignedInfo(
                    signature.newCanonicalizationMethod(CanonicalizationMethod.EXCLUSIVE, null as C14NMethodParameterSpec?),
                    signature.newSignatureMethod(SignatureMethod.RSA_SHA256, null),
                    listOf(reference),
                )
            val keyInfo = signature.keyInfoFactory.newKeyInfo(listOf(signature.keyInfoFactory.newX509Data(listOf(certificate))))
            val subject = assertion.getElementsByTagNameNS("urn:oasis:names:tc:SAML:2.0:assertion", "Subject").item(0)
            signature.newXMLSignature(signedInfo, keyInfo).sign(DOMSignContext(privateKey, assertion, subject))
        }
        val output = StringWriter()
        TransformerFactory.newInstance().newTransformer().transform(DOMSource(document), StreamResult(output))
        val result = if (tampered) output.toString().replace("Synthetic User", "Tampered User") else output.toString()
        return Base64.getEncoder().encodeToString(result.toByteArray())
    }
}
