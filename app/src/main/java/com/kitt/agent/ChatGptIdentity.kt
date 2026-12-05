package com.kitt.agent

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.crypto.RSASSAVerifier
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jwt.SignedJWT
import org.json.JSONObject
import java.security.MessageDigest

internal class ChatGptSession(
    val clientId: String,
    val subject: String,
    val accessToken: String,
    val expiresAt: Long
) {
    fun valid(): Boolean = System.currentTimeMillis() < expiresAt - 30_000
}

internal object ChatGptIdentity {
    fun verify(data: JSONObject, expectedSubject: String?): ChatGptSession {
        val clientId = data.getString("client_id")
        val expectedNonce = data.getString("nonce")
        val token = data.getJSONObject("token")
        val raw = token.optString("id_token")
        require(raw.length in 1..65536 && expectedNonce.isNotBlank()) { "INVALID_ID_TOKEN" }
        val jwt = try { SignedJWT.parse(raw) } catch (_: Exception) { throw LoginFailure("INVALID_ID_TOKEN") }
        require(jwt.header.algorithm == JWSAlgorithm.RS256 && !jwt.header.keyID.isNullOrBlank()) {
            "INVALID_SIGNING_HEADER"
        }
        val keys = JWKSet.parse(data.getJSONObject("jwks").toString()).keys.filter {
            it.keyID == jwt.header.keyID
        }
        val key = keys.singleOrNull() as? RSAKey ?: throw LoginFailure("UNKNOWN_SIGNING_KEY")
        require((key.algorithm == null || key.algorithm == JWSAlgorithm.RS256) &&
            (key.keyUse == null || key.keyUse.identifier() == "sig") &&
            (key.keyOperations.isNullOrEmpty() || key.keyOperations.any { it.identifier() == "verify" }) &&
            key.size() >= 2048 && jwt.verify(RSASSAVerifier(key.toRSAPublicKey()))) {
            "INVALID_SIGNATURE"
        }
        val claims = jwt.jwtClaimsSet
        val now = System.currentTimeMillis()
        val subject = claims.subject
        require(claims.issuer == "https://auth.openai.com") { "INVALID_ISSUER" }
        require(claims.audience.contains(clientId) &&
            (claims.audience.size == 1 || claims.getStringClaim("azp") == clientId)) { "INVALID_AUDIENCE" }
        require(claims.expirationTime != null && claims.expirationTime.time > now - 5000 &&
            claims.issueTime != null && claims.issueTime.time <= now + 5000 &&
            (claims.notBeforeTime == null || claims.notBeforeTime.time <= now + 5000)) { "INVALID_TOKEN_TIME" }
        require(!subject.isNullOrBlank()) { "INVALID_SUBJECT" }
        require(MessageDigest.isEqual(claims.getStringClaim("nonce")?.toByteArray() ?: byteArrayOf(),
            expectedNonce.toByteArray())) { "INVALID_NONCE" }
        require(expectedSubject == null || expectedSubject == subject) { "ACCOUNT_MISMATCH" }
        require("chatgpt.tokens.use.direct" in token.optString("scope").split(Regex("\\s+"))) {
            "PLAN_PERMISSION_MISSING"
        }
        val access = token.optString("access_token")
        val lifetime = token.optLong("expires_in", -1)
        require(token.optString("token_type").equals("Bearer", ignoreCase = true) &&
            access.isNotBlank() && access.length <= 65536 && lifetime in 31..86400) { "INVALID_ACCESS_TOKEN" }
        return ChatGptSession(clientId, subject, access, now + lifetime * 1000)
    }
}
