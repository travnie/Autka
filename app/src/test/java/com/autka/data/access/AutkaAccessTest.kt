package com.autka.data.access

import android.app.Application
import java.security.MessageDigest
import java.util.Base64
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AutkaAccessTest {
    @Test
    fun credentialsAreScopedToTheProductionOrigin() {
        assertTrue(AutkaAccess.owns("${AutkaAccess.RESOURCE}/offers".toHttpUrl()))
        assertTrue(AutkaAccess.owns("${AutkaAccess.RESOURCE}/images/example".toHttpUrl()))
        assertFalse(AutkaAccess.owns("https://cargate.travny.workers.dev.example.com/offers".toHttpUrl()))
        assertFalse(AutkaAccess.owns("https://cargate.travny.workers.dev:8443/offers".toHttpUrl()))
        assertFalse(AutkaAccess.owns("http://cargate.travny.workers.dev/offers".toHttpUrl()))
    }

    @Test
    fun authorizationUsesResourceBoundCodeFlowWithFreshPkceAndState() {
        val first = AutkaAccess.authorizationRequest()
        val second = AutkaAccess.authorizationRequest()
        val url = first.toUri()

        assertEquals(AutkaAccess.RESOURCE, url.getQueryParameter("resource"))
        assertEquals(AutkaAccess.REDIRECT_URI, url.getQueryParameter("redirect_uri"))
        assertEquals("code", url.getQueryParameter("response_type"))
        assertEquals("S256", url.getQueryParameter("code_challenge_method"))
        val verifier = requireNotNull(first.codeVerifier)
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        val expectedChallenge = Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        assertEquals(expectedChallenge, url.getQueryParameter("code_challenge"))
        assertTrue(verifier.length >= 43)
        assertTrue(first.state.orEmpty().isNotBlank())
        assertNotEquals(first.state, second.state)
        assertNotEquals(first.codeVerifier, second.codeVerifier)
    }
}
