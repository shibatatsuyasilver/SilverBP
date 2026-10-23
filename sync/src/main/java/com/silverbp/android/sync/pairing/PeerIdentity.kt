package com.silverbp.android.sync.pairing

/** Device identifiers are protocol identifiers, never preference account names or free-form labels. */
object PeerIdentity {
    private val format = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")

    fun validate(deviceId: String) {
        require(format.matches(deviceId)) { "Invalid device identifier" }
    }
}
