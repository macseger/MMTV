package com.example.mmtv.api

import android.util.Log
import okhttp3.*
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.atomic.AtomicInteger

internal object TmdbNetwork {
    private const val TAG = "MMTVTmdb"
    private val emitted = AtomicInteger()

    fun diagnostic(event: String) {
        if (emitted.get() < 150 && Log.isLoggable(TAG, Log.DEBUG) && emitted.incrementAndGet() <= 150) {
            Log.d(TAG, event)
        }
    }

    fun dns(upstream: Dns = Dns.SYSTEM) = object : Dns {
        override fun lookup(hostname: String): List<java.net.InetAddress> {
            val addresses = upstream.lookup(hostname)
            return when (hostname) {
                "api.themoviedb.org", "image.tmdb.org" -> addresses.sortedBy { it !is Inet4Address }
                else -> addresses
            }
        }
    }

    fun clientBuilder(label: String) = OkHttpClient.Builder().dns(dns())
        .eventListener(object : EventListener() {
            override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
                diagnostic("$label connect IPv${if (inetSocketAddress.address is Inet4Address) 4 else 6}")
            }

            override fun secureConnectEnd(call: Call, handshake: Handshake?) {
                diagnostic("$label TLS=${handshake?.tlsVersion?.javaName}")
            }

            override fun responseHeadersEnd(call: Call, response: Response) {
                diagnostic("$label HTTP=${response.code}")
            }

            override fun callFailed(call: Call, ioe: java.io.IOException) {
                diagnostic("$label failure=${ioe.javaClass.simpleName}")
            }
        })
}
