package com.kitt.agent

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.Date

class ChatGptIdentityTest {
    companion object {
        private val signingKey = RSAKeyGenerator(2048).keyID("test").generate()
        private const val CLIENT = "oaiapp_test"
        private const val NONCE = "test-nonce"
    }

    private fun payload(nonce: String = NONCE, audience: String = CLIENT,
                        scope: String = "openid chatgpt.tokens.use.direct"): JSONObject {
        val now = System.currentTimeMillis()
        val claims = JWTClaimsSet.Builder().issuer("https://auth.openai.com")
            .subject("test-subject").audience(audience).issueTime(Date(now))
            .expirationTime(Date(now + 300_000)).claim("nonce", nonce).build()
        val signed = SignedJWT(JWSHeader.Builder(JWSAlgorithm.RS256).keyID("test").build(), claims)
        signed.sign(RSASSASigner(signingKey))
        val jwks = JSONObject(JWKSet(signingKey.toPublicJWK()).toString())
        // An optional empty key_ops array is not an authorization restriction.
        jwks.getJSONArray("keys").getJSONObject(0).put("key_ops", org.json.JSONArray())
        return JSONObject().put("client_id", CLIENT).put("nonce", NONCE)
            .put("jwks", jwks).put("token", JSONObject().put("id_token", signed.serialize())
                .put("token_type", "Bearer").put("access_token", "synthetic-token")
                .put("expires_in", 3600).put("scope", scope))
    }

    @Test fun acceptsVerifiedIdentity() {
        val session = ChatGptIdentity.verify(payload(), null)
        assertEquals("test-subject", session.subject)
    }

    @Test fun rejectsWrongNonce() {
        assertEquals("INVALID_NONCE", assertThrows(IllegalArgumentException::class.java) {
            ChatGptIdentity.verify(payload(nonce = "wrong"), null)
        }.message)
    }

    @Test fun rejectsWrongAudience() {
        assertEquals("INVALID_AUDIENCE", assertThrows(IllegalArgumentException::class.java) {
            ChatGptIdentity.verify(payload(audience = "oaiapp_other"), null)
        }.message)
    }

    @Test fun requiresGrantedPlanPermission() {
        assertEquals("PLAN_PERMISSION_MISSING", assertThrows(IllegalArgumentException::class.java) {
            ChatGptIdentity.verify(payload(scope = "openid"), null)
        }.message)
    }

    @Test fun rejectsDifferentAccount() {
        assertEquals("ACCOUNT_MISMATCH", assertThrows(IllegalArgumentException::class.java) {
            ChatGptIdentity.verify(payload(), "other-subject")
        }.message)
    }
}
