package com.example.mmtv

import android.app.Application
import com.example.mmtv.api.ProviderTraffic
import com.example.mmtv.api.NetworkDiagnostics
import java.security.MessageDigest
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.request.CachePolicy
import coil.util.DebugLogger

class MmtvApplication : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        val cooldowns = getSharedPreferences("provider_backoff", MODE_PRIVATE)
        fun key(host: String) = MessageDigest.getInstance("SHA-256").digest(host.toByteArray())
            .joinToString("") { "%02x".format(it) }
        ProviderTraffic.persistence(
            { host -> cooldowns.getLong(key(host), 0L) },
            { host, until -> cooldowns.edit().putLong(key(host), until).apply() }
        )
        NetworkDiagnostics.configureLocalCapture(
            { android.util.Log.isLoggable("MMTVNet", android.util.Log.DEBUG) },
            { sample -> android.util.Log.d("MMTVNet", sample.toString()) }
        )
        com.example.mmtv.util.StartupDiagnostics.initialize(this)
        com.example.mmtv.util.OverlayDiagnostics.initialize(this)
    }

    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .callFactory(ProviderTraffic.images)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.25) // Use 25% of available memory for images
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    .maxSizeBytes(100 * 1024 * 1024) // 100MB disk cache
                    .build()
            }
            .crossfade(false) // Inaktivera crossfade på TV för snabbare rendering
            .allowHardware(true) // Säkerställ hårdvaruacceleration
            .respectCacheHeaders(false)
            .diskCachePolicy(CachePolicy.ENABLED)
            .memoryCachePolicy(CachePolicy.ENABLED)
            // .logger(DebugLogger()) // Ta bort loggning i "produktionsliknande" testning för prestanda
            .build()
    }
}
