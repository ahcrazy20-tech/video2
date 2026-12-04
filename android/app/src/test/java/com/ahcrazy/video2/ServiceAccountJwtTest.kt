package com.ahcrazy.video2

import com.ahcrazy.video2.core.util.ServiceAccountJwt
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ServiceAccountJwtTest {
    private fun accountJson(pem: String) = JSONObject().put("type", "service_account").put("project_id", "demo-proj")
        .put("client_email", "bot@demo-proj.iam.gserviceaccount.com").put("private_key", pem).toString()

    @Test fun rejectsFilesThatAreNotServiceAccounts() {
        assertNull(ServiceAccountJwt.parse("""{"type":"authorized_user"}"""))
        assertNull(ServiceAccountJwt.parse("not json"))
        assertNull(ServiceAccountJwt.parse(JSONObject(accountJson("-----BEGIN PRIVATE KEY-----\nAAAA\n-----END PRIVATE KEY-----"))
            .put("token_uri", "http://evil.example/token").toString()))
    }

    @Test fun assertionIsSignedWithTheAccountsKey() {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val pem = "-----BEGIN PRIVATE KEY-----\n" + Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(pair.private.encoded) + "\n-----END PRIVATE KEY-----\n"
        val account = ServiceAccountJwt.parse(accountJson(pem))
        assertNotNull(account)
        val jwt = ServiceAccountJwt.assertion(account!!, "https://www.googleapis.com/auth/datastore", 1_000L)
        val (h, c, s) = jwt.split('.')
        val claims = JSONObject(String(Base64.getUrlDecoder().decode(c)))
        assertEquals("bot@demo-proj.iam.gserviceaccount.com", claims.getString("iss"))
        assertEquals(1_000L, claims.getLong("iat"))
        val verify = Signature.getInstance("SHA256withRSA").apply { initVerify(pair.public); update("$h.$c".toByteArray()) }
        assertTrue(verify.verify(Base64.getUrlDecoder().decode(s)))
    }
}
