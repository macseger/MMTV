package com.example.mmtv.api

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.net.Inet6Address
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal object SwedishXmlTv {
    val source = "https://iptv-epg.org/files/epg-se.xml".toHttpUrl()
    private const val MAX_REDIRECTS = 3
    private const val MAX_XML_BYTES = 32L * 1024 * 1024

    internal fun ordered(addresses: List<InetAddress>) = addresses.sortedBy { it is Inet6Address }

    // No provider interceptors, cookies, credentials, or shared connection pool.
    private val client by lazy {
        OkHttpClient.Builder()
            .dns(object : Dns {
                override fun lookup(hostname: String) = ordered(Dns.SYSTEM.lookup(hostname))
            })
            .cookieJar(CookieJar.NO_COOKIES)
            .followRedirects(false).followSslRedirects(false)
            .connectTimeout(6, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS).build()
    }

    internal fun redirect(from: HttpUrl, location: String?, followed: Int): HttpUrl {
        val target = location?.let(from::resolve)
        if (followed >= MAX_REDIRECTS || target == null || !target.isHttps ||
            target.host != source.host || target.port != 443 ||
            target.username.isNotEmpty() || target.password.isNotEmpty()) {
            throw IOException("Rejected XMLTV redirect")
        }
        return target
    }

    // Called on Dispatchers.IO. Cancellation interrupts a pending TLS handshake or body read.
    suspend fun download(file: File) {
        var url = source
        for (hop in 0..MAX_REDIRECTS) {
            val next = suspendCancellableCoroutine<HttpUrl?> { continuation ->
                val call = client.newCall(Request.Builder().url(url).header("User-Agent", ProviderAgent.default).build())
                continuation.invokeOnCancellation { call.cancel() }
                try {
                    val result = call.execute().use { response ->
                        when (response.code) {
                            301, 302, 303, 307, 308 -> redirect(url, response.header("Location"), hop)
                            200 -> {
                                val input = response.body!!.byteStream().buffered()
                                input.mark(2)
                                val gzip = input.read() == 0x1f && input.read() == 0x8b
                                input.reset()
                                val decoded = if (gzip) GZIPInputStream(input) else input
                                decoded.use { stream ->
                                    file.outputStream().buffered().use { output ->
                                        val buffer = ByteArray(32768)
                                        var total = 0L
                                        while (continuation.isActive) {
                                            val count = stream.read(buffer)
                                            if (count < 0) break
                                            total += count
                                            if (total > MAX_XML_BYTES) throw IOException("Oversized XMLTV")
                                            output.write(buffer, 0, count)
                                        }
                                    }
                                }
                                null
                            }
                            else -> throw IOException("XMLTV HTTP ${response.code}")
                        }
                    }
                    continuation.resume(result)
                } catch (failure: Exception) {
                    continuation.resumeWithException(failure)
                }
            } ?: return
            url = next
        }
    }
}
