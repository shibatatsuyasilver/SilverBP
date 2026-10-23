package com.silverbp.android.sync.care

import com.silverbp.android.sync.transport.NoiseXk
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class CareCipherTest {
    private val sender = NoiseXk.generateKeyPair()
    private val receiver = NoiseXk.generateKeyPair()
    private val grant = CareGrant("grant", "sender", CareRecipientKind.Device, "receiver", "receiver", "member", "Alice", 1, 0, 200, 0, 300)
    private val rows = listOf(CareRecord("r", "member", CareDataType.BloodPressure, 100, mapOf("systolic" to "120")))

    @Test fun `paired keys round trip with independent nonces`() {
        val a = CareCipher.seal(grant, rows, "sequence", sender.privateKey, receiver.publicKey)
        val b = CareCipher.seal(grant, rows, "sequence", sender.privateKey, receiver.publicKey)
        assertNotEquals(a.nonce, b.nonce)
        assertEquals(rows, CareCipher.open(a, "sequence", receiver.privateKey, sender.publicKey))
    }

    @Test fun `another recipient grant revision scope or sequence cannot decrypt`() {
        val sealed = CareCipher.seal(grant, rows, "sequence", sender.privateKey, receiver.publicKey)
        for (scope in listOf(grant.copy(id = "other"), grant.copy(revision = 2), grant.copy(until = 201), grant.copy(memberId = "other"))) {
            assertThrows(Exception::class.java) { CareCipher.open(sealed.copy(grant = scope), "sequence", receiver.privateKey, sender.publicKey) }
        }
        assertThrows(Exception::class.java) { CareCipher.open(sealed, "replayed-as-new", receiver.privateKey, sender.publicKey) }
        assertThrows(Exception::class.java) { CareCipher.open(sealed, "sequence", NoiseXk.generateKeyPair().privateKey, sender.publicKey) }
        val damaged = Base64.getDecoder().decode(sealed.ciphertext!!).also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertThrows(Exception::class.java) { CareCipher.open(sealed.copy(ciphertext = Base64.getEncoder().encodeToString(damaged)), "sequence", receiver.privateKey, sender.publicKey) }
    }
}
