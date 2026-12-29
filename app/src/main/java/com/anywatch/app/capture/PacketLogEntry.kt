package com.anywatch.app.capture

data class PacketLogEntry(
    val timestampMs: Long,
    val direction: String, // TX, RX, INFO, WARN
    val protocol: String,
    val summary: String,
    val hexPayload: String
)
