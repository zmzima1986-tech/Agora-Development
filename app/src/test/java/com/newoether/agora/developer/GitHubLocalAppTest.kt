package com.newoether.agora.developer

import org.junit.Assert.*
import org.junit.Test
import org.bouncycastle.openssl.jcajce.JcaPEMWriter
import java.io.StringWriter
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import org.json.JSONObject

class GitHubLocalAppTest {
    @Test fun manifestIsPrivateAndHasOnlyProjectPermissions() {
        val row = githubAppManifest("http://127.0.0.1:1234/callback", "Fixture")
        assertFalse(row.getBoolean("public"))
        assertFalse(row.getJSONObject("hook_attributes").getBoolean("active"))
        val permissions = row.getJSONObject("default_permissions")
        assertEquals(setOf("contents", "actions", "workflows", "pull_requests"), permissions.keys().asSequence().toSet())
        for (key in permissions.keys()) assertEquals("write", permissions.getString(key))
    }

    @Test fun callbackRejectsWrongStateHostPathDuplicatesAndBadCode() {
        val code = "a".repeat(32)
        val path = "/agora/nonce/complete"
        val valid = "$path?code=$code&state=state"
        assertEquals(code, githubManifestCallbackCode(valid, path, "state"))
        for (invalid in listOf(valid.replace("state=state", "state=other"), "$valid&state=state",
            "https://evil.example$valid", "//evil.example$valid", "/other?code=$code&state=state",
            valid.replace(code, "short"), "$valid#fragment")) {
            assertNull(invalid, githubManifestCallbackCode(invalid, path, "state"))
        }
    }

    @Test fun jwtIsSignedByAppPrivateKeyAndExpiresWithinTenMinutes() {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val writer = StringWriter()
        JcaPEMWriter(writer).use { it.writeObject(pair.private) }
        val app = GitHubLocalApp(123L, "fixture", writer.toString(), java.util.UUID.randomUUID().toString())
        val jwt = githubAppJwt(app, 1700000000L).split('.')
        assertEquals(3, jwt.size)
        val claims = JSONObject(String(Base64.getUrlDecoder().decode(jwt[1]), Charsets.UTF_8))
        assertEquals("123", claims.getString("iss"))
        assertEquals(1699999940L, claims.getLong("iat"))
        assertEquals(1700000480L, claims.getLong("exp"))
        val valid = Signature.getInstance("SHA256withRSA").apply {
            initVerify(pair.public)
            update("${jwt[0]}.${jwt[1]}".toByteArray(Charsets.UTF_8))
        }.verify(Base64.getUrlDecoder().decode(jwt[2]))
        assertTrue(valid)
        assertFalse(app.toString().contains("PRIVATE KEY"))
    }
}
