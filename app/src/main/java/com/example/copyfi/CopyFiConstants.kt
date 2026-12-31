package com.example.copyfi

object CopyFiConstants {
    const val APP_NAME = "CopyFi"
    const val APP_VERSION = "1.0.2"
    const val PROTOCOL_VERSION = 1

    const val DEFAULT_DISCOVERY_PORT = 38525
    const val DEFAULT_SHARE_PORT = 38526
    const val MULTICAST_GROUP = "239.255.77.88"
    const val MDNS_ADDR = "224.0.0.251"
    const val MDNS_PORT = 5353

    const val BLOCK_SIZE = 1024 * 1024 // 1 MiB resumable encrypted block size (low GC churn on mobile)
    const val CHUNK_SIZE = 1024 * 1024 // 1 MiB streaming buffer
    const val UPLOAD_READ_SIZE = 256 * 1024
    const val FSYNC_INTERVAL_BYTES = 16L * 1024 * 1024

    const val DEFAULT_BT_CHANNEL = 4
    const val BT_CHUNK_SIZE = 64 * 1024
    const val BT_SPP_UUID = "00001101-0000-1000-8000-00805F9B34FB"

    const val MAX_HISTORY = 250
    const val MAX_LOGS = 300
    const val MAX_WALK_FILES = 200_000
    const val MAX_ZIP_FILES = 100_000

    val AVATAR_PALETTE = listOf(
        "#0A84FF", "#00BFA6", "#5E5CE6", "#FF9F0A",
        "#30D158", "#FF375F", "#64D2FF", "#BF5AF2",
    )
}
