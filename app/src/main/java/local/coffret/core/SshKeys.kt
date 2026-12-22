package local.coffret.core

import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.util.OpenSSHPrivateKeyUtil
import org.bouncycastle.crypto.util.OpenSSHPublicKeyUtil
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

object SshKeys {
    /** The values of a new Ed25519 key, in OpenSSH's own formats. */
    fun generate(): Map<String, String> {
        val key = Ed25519PrivateKeyParameters(SecureRandom())
        val public = OpenSSHPublicKeyUtil.encodePublicKey(key.generatePublicKey())
        val body = Base64.getMimeEncoder(70, "\n".toByteArray()).encodeToString(OpenSSHPrivateKeyUtil.encodePrivateKey(key))
        return mapOf(
            "privateKey" to "-----BEGIN OPENSSH PRIVATE KEY-----\n$body\n-----END OPENSSH PRIVATE KEY-----\n",
            "publicKey" to "ssh-ed25519 " + Base64.getEncoder().encodeToString(public),
            "keyFingerprint" to "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(public)),
        )
    }
}
