package ru.e1173.nookast.auth

import java.io.IOException
import java.net.ConnectException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.assertEquals
import org.junit.Test

/** BL-030: a failed sign-in says what to check. */
class LoginNetworkErrorTest {
    @Test
    fun `each failure names its own cause`() {
        assertEquals(LoginError.UNKNOWN_HOST, loginNetworkError(UnknownHostException("pods.example"), hasNetwork = true))
        assertEquals(LoginError.TLS, loginNetworkError(SSLHandshakeException("no trust anchor"), hasNetwork = true))
        assertEquals(LoginError.UNREACHABLE, loginNetworkError(ConnectException("refused"), hasNetwork = true))
        assertEquals(LoginError.UNREACHABLE, loginNetworkError(IOException("timeout"), hasNetwork = true))
    }

    @Test
    fun `without a network the address is not blamed`() {
        assertEquals(LoginError.NO_NETWORK, loginNetworkError(UnknownHostException("pods.example"), hasNetwork = false))
    }
}
