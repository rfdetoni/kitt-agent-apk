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
        val raw = token.getString("id_token")
        require(raw.length in 1..65536 && expectedNonce.isNotBlank()) { "INVALID_ID_TOKEN" }
        val jwt = SignedJWT.parse(raw)
        require(jwt.header.algorithm == JWSAlgorithm.RS256 && !jwt.header.keyID.isNullOrBlank()) {
            "INVALID_SIGNING_HEADER"
        }
        val keys = JWKSet.parse(data.getJSONObject("jwks").toString()).keys.filter {
            it.keyID == jwt.header.keyID
        }
        val key = keys.singleOrNull() as? RSAKey ?: error("UNKNOWN_SIGNING_KEY")
        require((key.algorithm == null || key.algorithm == JWSAlgorithm.RS256) &&
            (key.keyUse == null || key.keyUse.identifier() == "sig") &&
            (key.keyOperations == null || key.keyOperations.any { it.identifier() == "verify" }) &&
            key.size() >= 2048 && jwt.verify(RSASSAVerifier(key.toRSAPublicKey()))) {
            "INVALID_SIGNATURE"
        }
        val claims = jwt.jwtClaimsSet
        val now = System.currentTimeMillis()
        val subject = claims.subject
        require(claims.issuer == "https://auth.openai.com" &&
            claims.audience.contains(clientId) &&
            (claims.audience.size == 1 || claims.getStringClaim("azp") == clientId) &&
            claims.expirationTime != null && claims.expirationTime.time > now &&
            claims.issueTime != null && claims.issueTime.time <= now + 5000 &&
            (claims.notBeforeTime == null || claims.notBeforeTime.time <= now + 5000) &&
            !subject.isNullOrBlank() &&
            MessageDigest.isEqual(claims.getStringClaim("nonce")?.toByteArray() ?: byteArrayOf(),
                expectedNonce.toByteArray())) { "INVALID_IDENTITY" }
        require(expectedSubject == null || expectedSubject == subject) { "ACCOUNT_MISMATCH" }
        require("chatgpt.tokens.use.direct" in token.getString("scope").split(Regex("\\s+"))) {
            "PLAN_PERMISSION_MISSING"
        }
        val access = token.getString("access_token")
        val lifetime = token.getLong("expires_in")
        require(token.getString("token_type").equals("Bearer", ignoreCase = true) &&
            access.isNotBlank() && access.length <= 65536 && lifetime in 31..86400) { "INVALID_ACCESS_TOKEN" }
        return ChatGptSession(clientId, subject, access, now + lifetime * 1000)
    }
}
