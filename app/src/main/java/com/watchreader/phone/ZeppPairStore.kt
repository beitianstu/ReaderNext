package com.watchreader.phone

import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom

internal data class ZeppPair(val port: Int, val key: String, val pairedByQr: Boolean = false) {
    init {
        require(port in 1024..65535 && key.matches(PAIR_KEY))
    }
    val shortCode get() = "$port-$key"
}

private val PAIR_KEY = Regex("[0-9A-Za-z]{8,32}")
private val shortPair = Regex("""(\d{1,5})-([0-9A-Za-z]{8,32})""")
private val watchPair = Regex("""RN:(\d{1,5}):([0-9A-Za-z]{8,32})""")
private val urlPath = Regex("""/rn-zepp/([0-9A-Za-z]{8,32})/?""")

internal fun parsePairInput(raw: String): ZeppPair? {
    val text = raw.trim()
    if (text.length > 512) return null
    val parts = (watchPair.matchEntire(text) ?: shortPair.matchEntire(text))?.groupValues
    if (parts != null) {
        val port = parts[1].toInt().takeIf { it in 1024..65535 } ?: return null
        return ZeppPair(port, parts[2])
    }
    val uri = runCatching { URI(text) }.getOrNull() ?: return null
    if (uri.scheme != "http" || uri.host == null || uri.userInfo != null || uri.port !in 1024..65535) return null
    val key = urlPath.matchEntire(uri.rawPath)?.groupValues?.get(1) ?: return null
    return ZeppPair(uri.port, key)
}

internal fun File.writeZeppJson(json: String) {
    val target = toPath().toAbsolutePath()
    val tmp = Files.createTempFile(target.parent, ".zepp-", ".tmp")
    try {
        Files.write(tmp, json.toByteArray(Charsets.UTF_8))
        Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } finally {
        Files.deleteIfExists(tmp)
    }
}

internal class ZeppPairStore(filesDir: File) {
    private val file = File(filesDir, "zepp_pair.json")
    fun current(): ZeppPair = synchronized(lock) {
        if (file.exists()) {
            val row = ZeppJson.objectOf(file.readText())
            return@synchronized ZeppPair(row["port"].toString().toInt(),
                row["key"] as String, row["pairedByQr"] == true)
        }
        val random = SecureRandom()
        val key = buildString { repeat(11) { append("0123456789ABCDEF"[random.nextInt(16)]) } }
        ZeppPair(45821, key).also(::save)
    }

    fun save(pair: ZeppPair) = synchronized(lock) {
        file.writeZeppJson(ZeppJson.encode(mapOf("port" to pair.port, "key" to pair.key, "pairedByQr" to pair.pairedByQr)))
    }
    private companion object { val lock = Any() }
}
