package com.example.mmtv.api

import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import com.example.mmtv.BuildConfig
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit

object ProviderAgent {
    val default = "MMTV/${BuildConfig.VERSION_NAME}"
    fun valid(value: String) = value.length <= 256 && value.all { it in ' '..'~' }
}

object ApiClient {
    fun normalizeHost(value: String): String? {
        val raw = value.trim()
        if (raw.isEmpty() || raw.any { it.isWhitespace() || it == '\\' }) return null
        val input = if ("://" in raw) raw else "http://$raw"
        val authority = input.substringAfter("://").substringBefore('/')
        if (authority.isEmpty() || '@' in authority || authority.endsWith(':')) return null
        val url = input.toHttpUrlOrNull() ?: return null
        if (url.query != null || url.fragment != null || url.host == ".") return null
        return url.toString().trimEnd('/')
    }

    fun accountError(info: com.example.mmtv.model.UserInfo?): String? {
        val auth = info?.auth?.toString()?.trim()?.lowercase()
        val status = info?.status?.trim()?.lowercase()
        val expiry = info?.expDate?.toLongOrNull() ?: 0L
        return when {
            status == "expired" || expiry in 1..(System.currentTimeMillis() / 1000) -> "Konto har gått ut"
            status in setOf("banned", "disabled", "blocked", "suspended") -> "Konto är avstängt"
            auth !in setOf("1", "1.0", "true") -> "Ogiltiga inloggningsuppgifter"
            !status.isNullOrEmpty() && status !in setOf("active", "1") -> "Konto är inte aktivt"
            else -> null
        }
    }

    private data class Key(val server: String, val account: String, val agent: String, val login: Boolean)
    private var cached: Pair<Key, XCodesApi>? = null

    @Synchronized
    fun clear() { cached = null }

    @Synchronized
    fun getClient(baseUrl: String, account: String, agent: String, login: Boolean = false): XCodesApi {
        val key = Key(requireNotNull(normalizeHost(baseUrl)), account, agent, login)
        cached?.let { if (it.first == key) return it.second }
        return build(key).also { cached = key to it }
    }

    // Probing a different server must not evict the active account's client.
    internal fun probe(server: String, agent: String): XCodesApi =
        build(Key(server, "", agent, true))

    private fun build(key: Key): XCodesApi {
        val login = key.login
        val agent = key.agent
        val http = ProviderTraffic.configure(
            OkHttpClient.Builder(), key.server.toHttpUrl(), agent,
            if (login) NetworkDiagnostics.Kind.LOGIN else NetworkDiagnostics.Kind.CATALOG
        )
            // Xtream URLs carry credentials. Even a same-host redirect may downgrade TLS.
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(if (login) 8 else 30, TimeUnit.SECONDS)
            .readTimeout(if (login) 12 else 180, TimeUnit.SECONDS)
            .writeTimeout(if (login) 10 else 60, TimeUnit.SECONDS)
            .callTimeout(if (login) 20 else 0, TimeUnit.SECONDS)
            .build()
        val api = Retrofit.Builder()
            .baseUrl(key.server + "/")
            .client(http)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(XCodesApi::class.java)
        return api
    }
}
