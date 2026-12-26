package com.watchreader.phone

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Synthetic TXT only: real Android socket, transfer format and shutdown, no account or network. */
class ZeppTransferInstrumentation : Instrumentation() {
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }

    override fun onStart() {
        val result = Bundle()
        val executor = Executors.newSingleThreadExecutor()
        var file: File? = null
        var transfer: ZeppBookTransfer? = null
        var passed = false
        try {
            val input = File.createTempFile("zepp-test", ".txt", targetContext.cacheDir).also { file = it }
            val text = "第一章\n" + "中英文内容 📚。".repeat(32_000)
            input.writeText(text.replace("\n", "\r\n"), charset("GB18030"))
            var confirmed = false
            var progress = 0
            val prepared = ZeppBookTransfer.prepare(PhoneBook(input, "样本", "", input.length(), 0f), { progress = it }, { confirmed = it })
            transfer = prepared
            val running = executor.submit { prepared.run() }
            val address = prepared.address
            check(URI(address).host == "127.0.0.1")
            check(get(address + "/meta").getString("title") == "样本")
            val meta = get(address + "/meta")
            val id = meta.getString("id")
            check(meta.getInt("size") > 128 * 1024 && meta.getInt("chunkSize") == 1536)
            check(get(address.substringBeforeLast('/') + "/" + "0".repeat(32) + "/meta").has("error"))
            check(get("$address/chunk/$id/768").has("error"))
            check(get("$address/done/$id").has("error"))
            val output = java.io.ByteArrayOutputStream()
            while (output.size() < meta.getInt("size")) {
                val offset = output.size()
                val part = get("$address/chunk2/$id/$offset")
                check(part.getInt("offset") == offset)
                part.getString("hex").chunked(2).forEach { output.write(it.toInt(16)) }
            }
            val bytes = output.toByteArray()
            check(String(bytes, Charsets.UTF_8) == text)
            var checksum = 0x811c9dc5.toInt()
            bytes.forEach { checksum = (checksum xor (it.toInt() and 255)) * 0x01000193 }
            check(meta.getLong("hash") == (checksum.toLong() and 0xffffffffL))
            check(get("$address/done/$id").getBoolean("ok"))
            running.get(3, TimeUnit.SECONDS)
            check(confirmed && progress == 100)
            check(runCatching { get("$address/meta") }.isFailure)
            confirmed = false
            val duplicate = ZeppBookTransfer.prepare(PhoneBook(input, "样本", "", input.length(), 0f), {}, { confirmed = it })
            transfer = duplicate
            val duplicateRun = executor.submit { duplicate.run() }
            check(get("${duplicate.address}/meta").getString("id") == id)
            check(get("${duplicate.address}/already/$id").getBoolean("ok"))
            duplicateRun.get(3, TimeUnit.SECONDS)
            check(confirmed)
            val wifiAddress = checkNotNull(ZeppBookTransfer.wifiAddress(targetContext)) { "Emulator requires a private Wi-Fi address" }
            val wifi = ZeppBookTransfer.prepare(PhoneBook(input, "样本", "", input.length(), 0f), {}, {}, wifiAddress)
            transfer = wifi
            val wifiRun = executor.submit { wifi.run() }
            check(URI(wifi.address).host == wifiAddress.hostAddress)
            check(get("${wifi.address}/meta").getString("id") == id)
            check(get("${wifi.address}/already/$id").getBoolean("ok"))
            wifiRun.get(3, TimeUnit.SECONDS)
            passed = true
            result.putString("stream", "PASS: long TXT, loopback, same-phone Wi-Fi address, token, 1536-byte chunks, encoding, checksum, confirmation, shutdown\n")
        } catch (error: Throwable) {
            result.putString("stream", "FAIL: $error\n")
        } finally {
            transfer?.close()
            executor.shutdownNow()
            file?.delete()
        }
        finish(if (passed) Activity.RESULT_OK else Activity.RESULT_CANCELED, result)
    }

    private fun get(url: String): JSONObject {
        val uri = URI(url)
        return Socket().use { socket ->
            socket.connect(InetSocketAddress(uri.host, uri.port), 1500)
            socket.soTimeout = 3000
            socket.getOutputStream().write("GET ${uri.rawPath} HTTP/1.1\r\nHost: ${uri.host}:${uri.port}\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
            val response = socket.getInputStream().bufferedReader(Charsets.UTF_8).readText()
            JSONObject(response.substringAfter("\r\n\r\n"))
        }
    }
}
