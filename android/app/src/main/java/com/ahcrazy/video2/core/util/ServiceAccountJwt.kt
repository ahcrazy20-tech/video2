package com.ahcrazy.video2.core.util

import org.json.JSONObject
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64

/** Google service-account sign-in (JWT bearer): builds and signs the assertion that is exchanged for an access token. */
internal object ServiceAccountJwt {
    data class Account(val email: String, val privateKey: String, val projectId: String, val tokenUri: String)

    /** Reads the downloaded service-account JSON; null when it is not one (never throws, never echoes the key). */
    fun parse(json: String): Account? = runCatching {
        val o = JSONObject(json.trim())
        if (o.optString("type") != "service_account") return null
        val uri = o.optString("token_uri").ifBlank { "https://oauth2.googleapis.com/token" }
        if (!uri.startsWith("https://")) return null
        Account(o.getString("client_email"), o.getString("private_key"), o.getString("project_id"), uri)
            .takeIf { it.email.contains('@') && it.privateKey.contains("PRIVATE KEY") && it.projectId.isNotBlank() }
    }.getOrNull()

    private fun b64(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    fun assertion(account: Account, scope: String, nowSec: Long): String {
        val header = b64("""{"alg":"RS256","typ":"JWT"}""".toByteArray())
        val claims = b64(JSONObject().put("iss", account.email).put("scope", scope).put("aud", account.tokenUri)
            .put("iat", nowSec).put("exp", nowSec + 3000).toString().toByteArray())
        val pem = account.privateKey.replace("-----BEGIN PRIVATE KEY-----", "").replace("-----END PRIVATE KEY-----", "")
            .replace(Regex("\\s"), "")
        val key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(pem)))
        val signed = "$header.$claims"
        val sig = Signature.getInstance("SHA256withRSA").apply { initSign(key); update(signed.toByteArray()) }.sign()
        return "$signed.${b64(sig)}"
    }
}
