package com.silverbp.android.sync.protocol

import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.SyncRecord
import com.silverbp.android.sync.transport.Cbor
import com.silverbp.android.sync.transport.CborReader
import com.silverbp.android.sync.transport.CborWriter
import com.silverbp.android.sync.transport.SyncMessageType
import com.silverbp.android.sync.transport.SyncRecordCodec

/**
 * CBOR encoder/decoder for [ProtocolMessage]. Mirrors iOS
 * `ProtocolCodec.swift` byte-for-byte.
 *
 * Wire shapes (CBOR maps with integer keys):
 *
 *   HELLO        { 1: 1 (uint), 2: deviceId (text), 3: lastHlcSeen (text), 4?: prescriptionHistory (bool) }
 *   RECORDS      { 1: 5 (uint), 2: [bytes_of_each_SyncRecord] }
 *   ACK          { 1: 8 (uint), 2: hlc (text) }
 *   BYE          { 1: 9 (uint) }
 *
 * Each entry in `RECORDS.2` is the byte array produced by [SyncRecordCodec.encode]
 * — we wrap each record in a CBOR byte-string so the array length is decoupled
 * from the records' internal CBOR shapes.
 */
object ProtocolCodec {
    private const val KEY_TYPE = 1
    private const val KEY_DEVICE_ID = 2
    private const val KEY_LAST_HLC = 3
    private const val KEY_PRESCRIPTION_HISTORY = 4
    private const val KEY_RECORDS = 2
    private const val KEY_ACK_HLC = 2

    fun encode(msg: ProtocolMessage): ByteArray {
        val w = CborWriter()
        when (msg) {
            is ProtocolMessage.Hello -> {
                w.writeMapHeader(if (msg.supportsPrescriptionHistory) 4 else 3)
                w.writeUInt(KEY_TYPE.toLong()); w.writeUInt(SyncMessageType.HELLO.tag.toLong())
                w.writeUInt(KEY_DEVICE_ID.toLong()); w.writeText(msg.deviceId)
                w.writeUInt(KEY_LAST_HLC.toLong()); w.writeText(msg.lastHlcSeen.packed)
                if (msg.supportsPrescriptionHistory) {
                    w.writeUInt(KEY_PRESCRIPTION_HISTORY.toLong())
                    w.writeBool(true)
                }
            }
            is ProtocolMessage.Records -> {
                w.writeMapHeader(2)
                w.writeUInt(KEY_TYPE.toLong()); w.writeUInt(SyncMessageType.RECORDS.tag.toLong())
                w.writeUInt(KEY_RECORDS.toLong())
                w.writeArrayHeader(msg.records.size)
                for (rec in msg.records) {
                    w.writeBytes(SyncRecordCodec.encode(rec))
                }
            }
            is ProtocolMessage.Ack -> {
                w.writeMapHeader(2)
                w.writeUInt(KEY_TYPE.toLong()); w.writeUInt(SyncMessageType.ACK.tag.toLong())
                w.writeUInt(KEY_ACK_HLC.toLong()); w.writeText(msg.hlc.packed)
            }
            is ProtocolMessage.Bye -> {
                w.writeMapHeader(1)
                w.writeUInt(KEY_TYPE.toLong()); w.writeUInt(SyncMessageType.BYE.tag.toLong())
            }
            is ProtocolMessage.ProtocolError -> error("ProtocolError is a decode-only message")
        }
        return w.toByteArray()
    }

    fun decode(bytes: ByteArray): ProtocolMessage =
        runCatching { decodeStrict(bytes) }
            .getOrElse { ProtocolMessage.ProtocolError("malformed protocol message") }

    private fun decodeStrict(bytes: ByteArray): ProtocolMessage {
        val r = CborReader(bytes)
        val mapEntries = r.readMapHeader()
        var typeTag: Int? = null
        var deviceId: String? = null
        var lastHlc: String? = null
        var supportsPrescriptionHistory = false
        var records: List<SyncRecord>? = null
        var ackHlc: String? = null

        val seen = HashSet<Int>()
        repeat(mapEntries) {
            val key = r.readUIntInt()
            require(seen.add(key)) { "Duplicate protocol field" }
            // The codec is parsed greedily: we read the type first, but value
            // semantics for the same numeric key (2, 3) depend on the type.
            // We only know the type when we hit field 1 — so we decode each
            // value into the most likely slot for THAT type, post-resolving.
            when (key) {
                KEY_TYPE -> typeTag = r.readUIntInt()
                KEY_DEVICE_ID -> {
                    // KEY_DEVICE_ID == KEY_RECORDS == KEY_ACK_HLC == 2.
                    // Disambiguate by current major type peek.
                    when (r.peekMajorType()) {
                        Cbor.MT_TEXT -> {
                            // Hello.deviceId or Ack.hlc — both text. Stash as
                            // both candidates; resolution happens after typeTag
                            // is known.
                            val s = r.readText()
                            deviceId = s
                            ackHlc = s
                        }
                        Cbor.MT_ARRAY -> {
                            val n = r.readArrayHeader()
                            require(n <= 50_000) { "Too many records" }
                            // readBytes() advances the reader for every element even
                            // when the record's type is unknown; decodeOrNull then
                            // drops it so a newer peer's record can't abort the round.
                            records = (0 until n).mapNotNull {
                                SyncRecordCodec.decodeOrNull(r.readBytes())
                            }
                        }
                        else -> {
                            r.skipValue()
                        }
                    }
                }
                KEY_LAST_HLC -> lastHlc = r.readText()
                KEY_PRESCRIPTION_HISTORY -> supportsPrescriptionHistory = r.readBool()
                else -> r.skipValue()
            }
        }

        require(r.remaining == 0) { "Trailing protocol data" }
        if (typeTag == SyncMessageType.HELLO.tag && deviceId != null) {
            com.silverbp.android.sync.pairing.PeerIdentity.validate(deviceId!!)
        }
        val tag = typeTag
            ?: return ProtocolMessage.ProtocolError("missing type tag")
        return when (tag) {
            SyncMessageType.HELLO.tag -> ProtocolMessage.Hello(
                deviceId = deviceId
                    ?: return ProtocolMessage.ProtocolError("HELLO missing deviceId", tag),
                lastHlcSeen = Hlc(
                    lastHlc ?: return ProtocolMessage.ProtocolError("HELLO missing lastHlcSeen", tag),
                ),
                supportsPrescriptionHistory = supportsPrescriptionHistory,
            )
            SyncMessageType.RECORDS.tag -> ProtocolMessage.Records(
                records = records ?: emptyList(),
            )
            SyncMessageType.ACK.tag -> ProtocolMessage.Ack(
                hlc = Hlc(ackHlc ?: return ProtocolMessage.ProtocolError("ACK missing hlc", tag)),
            )
            SyncMessageType.BYE.tag -> ProtocolMessage.Bye
            else -> ProtocolMessage.ProtocolError("unknown protocol message type tag: $tag", tag)
        }
    }
}
