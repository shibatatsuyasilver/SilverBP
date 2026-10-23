package com.silverbp.android.sync.care

import com.silverbp.android.sync.transport.NoiseXk
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

@Serializable
enum class CareAction { Offer, Accept, Snapshot, Revoke }

@Serializable
data class CareEnvelope(
    val action: CareAction,
    val grant: CareGrant,
    val nonce: String? = null,
    val ciphertext: String? = null,
)

/** Inner encryption separates grants and revisions, in addition to the authenticated Noise channel. */
object CareCipher {
    private fun key(privateKey: ByteArray, peerPublic: ByteArray, grant: CareGrant): SecretKeySpec {
        val shared = NoiseXk.dh(privateKey, peerPublic)
        return try {
            val extract = Mac.getInstance("HmacSHA256").apply {
                init(SecretKeySpec(ByteArray(32), "HmacSHA256"))
            }.doFinal(shared)
            val info = "SilverBP/care/v1/${grant.id}/${grant.revision}/${grant.sourceDeviceId}/${grant.peerDeviceId}"
            val derived = Mac.getInstance("HmacSHA256").apply {
                init(SecretKeySpec(extract, "HmacSHA256"))
            }.doFinal(info.toByteArray(Charsets.UTF_8) + byteArrayOf(1))
            extract.fill(0)
            SecretKeySpec(derived, "AES").also { derived.fill(0) }
        } finally {
            shared.fill(0)
        }
    }

    private fun aad(grant: CareGrant, sequence: String): ByteArray =
        (Json.encodeToString(grant) + "/" + sequence).toByteArray(Charsets.UTF_8)

    fun seal(grant: CareGrant, records: List<CareRecord>, sequence: String, privateKey: ByteArray, peerPublic: ByteArray): CareEnvelope {
        val nonce = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(privateKey, peerPublic, grant), GCMParameterSpec(128, nonce))
        cipher.updateAAD(aad(grant, sequence))
        val encrypted = cipher.doFinal(Json.encodeToString(records).toByteArray(Charsets.UTF_8))
        return CareEnvelope(CareAction.Snapshot, grant, Base64.getEncoder().encodeToString(nonce), Base64.getEncoder().encodeToString(encrypted))
    }

    fun open(envelope: CareEnvelope, sequence: String, privateKey: ByteArray, peerPublic: ByteArray): List<CareRecord> {
        require(envelope.action == CareAction.Snapshot)
        val nonce = Base64.getDecoder().decode(requireNotNull(envelope.nonce))
        require(nonce.size == 12)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(privateKey, peerPublic, envelope.grant), GCMParameterSpec(128, nonce))
        cipher.updateAAD(aad(envelope.grant, sequence))
        val plain = cipher.doFinal(Base64.getDecoder().decode(requireNotNull(envelope.ciphertext)))
        return Json.decodeFromString(String(plain, Charsets.UTF_8))
    }
}
