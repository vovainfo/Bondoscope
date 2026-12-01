package ru.bondmobile

import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertPathValidatorException
import javax.net.ssl.SSLHandshakeException

class MoexDiagnosticsTest {
    @Test
    fun includesCertificateValidationCause() {
        val failure = SSLHandshakeException("TLS handshake failed").apply {
            initCause(CertPathValidatorException("Trust anchor for certification path not found"))
        }

        assertEquals("SSLHandshakeException -> CertPathValidatorException", issFailureReason(failure))
    }

    @Test
    fun identifiesFailuresWithoutLoggingRequestOrResponseContent() {
        assertEquals("SocketTimeoutException", issFailureReason(SocketTimeoutException("request URL")))
        assertEquals("UnknownHostException", issFailureReason(UnknownHostException("hostname")))
        assertEquals("JSONException", issFailureReason(JSONException("response body")))
    }
}
