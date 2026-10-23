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
    const val MAX_PLAINTEXT_BYTES = 2 * 1024 * 1024
    private const val MAX_CIPHERTEXT_BASE64_CHARS = ((MAX_PLAINTEXT_BYTES + 16 + 2) / 3) * 4

    private fun validate(grant: CareGrant, sequence: String) {
        grant.validate()
        require(sequence.isNotBlank() && sequence.length <= 128 && sequence.none { it.isISOControl() }) {
            "Invalid care sequence"
        }
    }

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
        validate(grant, sequence)
        CarePolicy.validateRecords(records)
        val plain = Json.encodeToString(records).toByteArray(Charsets.UTF_8)
        require(plain.size <= MAX_PLAINTEXT_BYTES) { "Care snapshot too large" }
        val nonce = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(privateKey, peerPublic, grant), GCMParameterSpec(128, nonce))
        cipher.updateAAD(aad(grant, sequence))
        val encrypted = try { cipher.doFinal(plain) } finally { plain.fill(0) }
        return CareEnvelope(CareAction.Snapshot, grant, Base64.getEncoder().encodeToString(nonce), Base64.getEncoder().encodeToString(encrypted))
    }

    fun open(envelope: CareEnvelope, sequence: String, privateKey: ByteArray, peerPublic: ByteArray): List<CareRecord> {
        require(envelope.action == CareAction.Snapshot)
        validate(envelope.grant, sequence)
        require(envelope.nonce?.length == 16) { "Invalid care nonce" }
        val encodedCiphertext = requireNotNull(envelope.ciphertext)
        require(encodedCiphertext.length in 24..MAX_CIPHERTEXT_BASE64_CHARS) { "Invalid care ciphertext size" }
        val nonce = Base64.getDecoder().decode(requireNotNull(envelope.nonce))
        require(nonce.size == 12)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(privateKey, peerPublic, envelope.grant), GCMParameterSpec(128, nonce))
        cipher.updateAAD(aad(envelope.grant, sequence))
        val encrypted = Base64.getDecoder().decode(encodedCiphertext)
        require(encrypted.size in 16..(MAX_PLAINTEXT_BYTES + 16)) { "Invalid care ciphertext size" }
        val plain = cipher.doFinal(encrypted)
        return try {
            Json.decodeFromString<List<CareRecord>>(String(plain, Charsets.UTF_8)).also(CarePolicy::validateRecords)
        } finally { plain.fill(0) }
    }
}
