package com.example.mmtv.api

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.example.mmtv.model.MediaSource
import com.example.mmtv.model.MetadataSource
import com.example.mmtv.model.Episode
import com.example.mmtv.model.MediaType
import com.example.mmtv.model.ContentIdentity
import com.example.mmtv.model.identity
import com.example.mmtv.model.playbackKey
import com.example.mmtv.database.MediaEntity
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.security.MessageDigest

class SessionManager private constructor(context: Context, private val stage: Stage?) {
    constructor(context: Context) : this(context, null)

    private data class Stage(val server: String, val suffix: String, val source: SessionManager)
    private val appContext = context.applicationContext
    private val masterKey = MasterKey.Builder(context)
        .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
        .build()

    private fun encrypted(name: String) = EncryptedSharedPreferences.create(
        appContext,
        name,
        masterKey,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )
    private val legacyPrefs: SharedPreferences = context.getSharedPreferences("mmtv_prefs", Context.MODE_PRIVATE)
    private val gson = Gson()

    private val global = encrypted("mmtv_secure_prefs")
    internal val generation: Long
    private val login: Triple<String, String, String>?
    val accountId: String?
    val storageSuffix: String
    private val prefs: SharedPreferences

    companion object {
        private val sessionLock = Any()
        private var recoveredStage = false
        private val activeSyncs = mutableSetOf<kotlinx.coroutines.Job>()

        fun fingerprint(host: String, user: String): String {
            val server = ApiClient.normalizeHost(host) ?: host.trimEnd('/')
            return MessageDigest.getInstance("SHA-256")
                .digest("${server.length}:$server$user".toByteArray())
                .joinToString("") { "%02x".format(it) }
        }
    }

    init {
        // Pin each worker/activity to one account, including during logout.
        synchronized(sessionLock) {
            migrateLegacyPrefs()
            if (!recoveredStage) {
                recoveredStage = true
                // Only on the first session in this process. A worker starting during a
                // live move must never mistake an in-progress import for an orphan.
                global.getString("pending_move", null)?.let { pending ->
                    runCatching { clearUnpublished(pending) }
                }
            }
            generation = global.getLong("session_generation", 0L)
            check(stage == null || stage.source.isCurrent())
            login = if (stage == null) readLogin() else requireNotNull(stage.source.login).copy(first = stage.server)
            accountId = login?.let { fingerprint(it.first, it.second) }
            // Bind the original files once, without renaming or deleting them. An
            // interrupted commit leaves either the old state or the complete decision.
            val ownerKey = "verified_legacy_owner_v65"
            if (!global.contains(ownerKey)) {
                val catalogOwner = global.getString("catalog_owner_fingerprint", null)
                val previousOwner = global.getString("legacy_owner", null)
                val verified = accountId != null && catalogOwner != null &&
                    catalogOwner == currentAccountFingerprint() &&
                    (previousOwner == null || previousOwner == accountId)
                val owner = if (verified) accountId else "unassigned"
                check(global.edit().putString(ownerKey, owner).commit())
            }
            storageSuffix = stage?.suffix ?: global.getString("binding_$accountId", null) ?: when (accountId) {
                null -> "_signed_out"
                global.getString(ownerKey, null) -> ""
                else -> "_$accountId"
            }
            prefs = if (storageSuffix.isEmpty()) global else encrypted("mmtv_secure_prefs$storageSuffix")
        }
        if (stage == null) login?.let { ProviderTraffic.registerImages(it.first) }
        migrateLocalPiconPreference()
    }

    private fun lineage() = global.getString("lineage_$accountId", null) ?: requireNotNull(accountId)

    internal fun checkDestination(server: String) = synchronized(sessionLock) {
        check(isCurrent() && stage == null)
        val id = fingerprint(server, requireNotNull(login).second)
        if (id == accountId) throw ChangeRejected("Ange en annan serveradress.")
        val occupied = global.getString("verified_legacy_owner_v65", null) == id ||
            global.contains("binding_$id") || global.contains("ua_$id") ||
            appContext.getDatabasePath("mmtv_database_$id").exists() ||
            java.io.File(appContext.applicationInfo.dataDir, "shared_prefs/mmtv_secure_prefs_$id.xml").exists()
        ServerChange.checkOwner(global.getString("lineage_$id", null), lineage(), occupied)
    }

    internal fun prepareDestination(server: String): SessionManager {
        checkDestination(server)
        val suffix = "_move_${java.util.UUID.randomUUID()}"
        check(global.edit().putString("pending_move", suffix).commit())
        val next = SessionManager(appContext, Stage(server, suffix, this))
        val editor = next.prefs.edit()
        for (key in listOf("auto_play_next", "use_external_se_epg", "show_playback_details",
            "use_tunneling", "use_local_picons", "sync_only_live", "tv_mode")) {
            if (prefs.contains(key)) editor.putBoolean(key, prefs.getBoolean(key, false))
        }
        check(editor.putInt("buffer_size", getBufferSize()).putString("metadata_source", getMetadataSource().name).commit())
        return next
    }

    internal fun discardStage() {
        check(stage != null && stage.source.isCurrent() && global.getString("binding_$accountId", null) != storageSuffix)
        com.example.mmtv.database.MediaDatabase.getDatabase(appContext, storageSuffix).close()
        clearUnpublished(storageSuffix)
    }

    private fun clearUnpublished(suffix: String) {
        check(suffix.matches(Regex("_move_[0-9a-f-]{36}")) && global.getString("pending_move", null) == suffix)
        check(global.all.none { (key, value) -> key.startsWith("binding_") && value == suffix })
        appContext.deleteDatabase("mmtv_database$suffix")
        appContext.deleteSharedPreferences("mmtv_secure_prefs$suffix")
        appContext.cacheDir.listFiles()?.filter { it.name.startsWith("${suffix}_") }?.forEach { it.delete() }
        global.edit().remove("pending_move").commit()
    }

    private data class EpisodeRef(val series: String, val title: String, val season: Int?, val number: Int?)
    private data class PendingEpisode(val ref: EpisodeRef, val position: Long, val duration: Long, val last: Boolean)

    internal fun restoreEpisodes(media: MediaSource, episodes: List<Episode>) {
        if (!isCurrent()) return
        val series = media.identity().key()
        val key = "pending_v2_$series"
        val json = prefs.getString(key, null) ?: return
        val pending = gson.fromJson(json, Array<PendingEpisode>::class.java)
        val editor = prefs.edit()
        val unresolved = pending.filter { saved ->
            val ref = saved.ref
            val episode = episodes.singleOrNull { it.title == ref.title &&
                ref.season == it.seasonNumber && ref.number == it.episodeNumber } ?: return@filter true
            val playback = media.playbackKey(episode) ?: return@filter true
            if (saved.last && !prefs.contains("last_v2_$series")) editor.putString("last_v2_$series", playback)
            if (!prefs.contains("pos_$playback")) {
                editor.putLong("pos_$playback", saved.position).putLong("duration_$playback", saved.duration)
            }
            editor.putString("ref_$playback", gson.toJson(ref))
            false
        }
        if (unresolved.isEmpty()) editor.remove(key) else editor.putString(key, gson.toJson(unresolved))
        editor.apply()
    }

    internal fun transferUserData(next: SessionManager, links: Map<ContentIdentity, MediaEntity>): Int {
        check(next.stage?.source === this && isCurrent())
        val old = prefs.all
        val editor = next.prefs.edit()
        val history = getHistory()
        val moved = ServerChange.history(history, links)
        editor.putString("watch_history", gson.toJson(moved))
        val bySeries = old.filterKeys { it.startsWith("ref_v2-episode:") }.map { (key, value) ->
            key.removePrefix("ref_") to gson.fromJson(value as String, EpisodeRef::class.java)
        }.groupBy { it.second.series }
        for ((source, target) in links) {
            if (source.type == MediaType.MOVIE) {
                ServerChange.movieProgress(old, source, target.identity()).forEach { (name, value) -> editor.putLong(name, value) }
            }
            if (source.type == MediaType.SERIES) {
                val before = source.key()
                val after = target.identity().key()
                val pending = bySeries[before].orEmpty().map { (ep, ref) ->
                    PendingEpisode(ref.copy(series = after), old["pos_$ep"] as? Long ?: 0L,
                        old["duration_$ep"] as? Long ?: 0L, old["last_v2_$before"] == ep)
                }.toMutableList()
                (old["pending_v2_$before"] as? String)?.let { json ->
                    pending += gson.fromJson(json, Array<PendingEpisode>::class.java).map {
                        it.copy(ref = it.ref.copy(series = after))
                    }
                }
                if (pending.isNotEmpty()) editor.putString("pending_v2_$after", gson.toJson(pending))
            }
        }
        check(editor.commit())
        return history.size - moved.size
    }

    // Only this one encrypted preferences commit publishes the staged Room database
    // and settings. A process death before publication leaves the source authoritative.
    internal fun activate(next: SessionManager) = synchronized(sessionLock) {
        val move = requireNotNull(next.stage)
        check(move.source === this && next.isCurrent())
        checkDestination(move.server)
        val id = requireNotNull(next.accountId)
        ServerChange.publish(requireNotNull(accountId), id, lineage(), move.server, move.suffix, generation,
            { global.getString(it, null) }) { updates, version ->
            val editor = global.edit().putLong("session_generation", version)
            updates.forEach { (key, value) ->
                if (value == null) editor.remove(key) else editor.putString(key, value)
            }
            editor.commit()
        }
        ApiClient.clear()
    }

    private fun migrateLocalPiconPreference() {
        if (prefs.contains("use_local_picons")) return
        val piconsDir = java.io.File(appContext.filesDir, "picons")
        val extracted = piconsDir.isDirectory && java.io.File(piconsDir, ".last_extracted").isFile
        prefs.edit { putBoolean("use_local_picons", extracted) }
    }

    private fun migrateLegacyPrefs() {
        val values = legacyPrefs.all
        if (values.isEmpty()) return
        val copied = "legacy_prefs_copied_v65"
        if (!global.getBoolean(copied, false)) {
            if (global.contains("is_logged_in") || global.contains("verified_legacy_owner_v65")) return
            val editor = global.edit()
            with(editor) {
                values.forEach { (key, value) ->
                    when (value) {
                        is String -> putString(key, value)
                        is Boolean -> putBoolean(key, value)
                        is Int -> putInt(key, value)
                        is Long -> putLong(key, value)
                        is Float -> putFloat(key, value)
                        is Set<*> -> putStringSet(key, value as Set<String>)
                    }
                }
            }
            check(editor.putBoolean(copied, true).commit())
        }
        // A restart after the encrypted commit only repeats this cleanup.
        legacyPrefs.edit(commit = true) { clear() }
    }

    fun interruptSyncForPlayback() = cancelSyncs(PlaybackPriority())

    fun interruptSyncForServerChange() = cancelSyncs(kotlinx.coroutines.CancellationException("Server change"))

    private fun cancelSyncs(reason: kotlinx.coroutines.CancellationException) {
        val jobs = synchronized(sessionLock) {
            if (!isCurrent()) return
            activeSyncs.toList()
        }
        jobs.forEach { it.cancel(reason) }
    }

    class PlaybackPriority : kotlinx.coroutines.CancellationException("Playback priority")

    suspend fun trackSync() {
        val job = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]!!
        synchronized(sessionLock) {
            if (!isCurrent()) throw kotlinx.coroutines.CancellationException("Inactive session")
            activeSyncs.add(job)
            job.invokeOnCompletion { synchronized(sessionLock) { activeSyncs.remove(job) } }
        }
    }

    fun isCurrent() = synchronized(sessionLock) {
        login != null && generation == global.getLong("session_generation", 0L)
    }

    fun saveLogin(host: String, user: String, pass: String, agent: String?) = synchronized(sessionLock) {
        check(generation == global.getLong("session_generation", 0L))
        global.edit(commit = true) {
            putLong("session_generation", generation + 1)
            if (agent != null) putString("ua_${fingerprint(host, user)}", agent.ifBlank { null })
            putString("host", host)
            putString("user", user)
            putString("pass", pass)
            putBoolean("is_logged_in", true)
        }
    }

    private fun readLogin(): Triple<String, String, String>? {
        val host = global.getString("host", null)
        val user = global.getString("user", null)
        val pass = global.getString("pass", null)
        return if (host != null && ApiClient.normalizeHost(host) != null && user != null && pass != null) {
            Triple(host, user, pass)
        } else null
    }

    fun getLogin() = login

    fun userAgent(id: String? = accountId): String =
        stage?.source?.userAgent() ?: global.getString("ua_$id", null) ?: ProviderAgent.default

    fun saveUserAgent(value: String) {
        require(accountId != null && ProviderAgent.valid(value))
        global.edit { putString("ua_$accountId", value.trim().ifEmpty { null }) }
    }

    private fun currentAccountFingerprint(): String? {
        val (host, user) = getLogin()?.let { it.first to it.second } ?: return null
        return MessageDigest.getInstance("SHA-256")
            .digest("$host|$user".toByteArray())
            .take(8)
            .joinToString("") { "%02x".format(it) }
    }

    private fun accountScopedKey(name: String): String? {
        val accountHash = currentAccountFingerprint() ?: return null
        return "account_${accountHash}_$name"
    }

    private fun getAccountScopedLong(name: String): Long =
        accountScopedKey(name)?.let { prefs.getLong(it, 0L) } ?: 0L

    private fun setAccountScopedLong(name: String, value: Long) = synchronized(sessionLock) {
        if (!isCurrent()) return@synchronized
        accountScopedKey(name)?.let { key -> prefs.edit { putLong(key, value) } }
    }

    // A manual batch survives process death. Never advance its lower bound on retry.
    fun requestedRefresh(type: MediaType) = getAccountScopedLong("requested_${type.name}")

    fun requestRefresh(types: List<MediaType>) = synchronized(sessionLock) {
        if (!isCurrent() || types.any { requestedRefresh(it) > 0 }) return@synchronized
        val now = System.currentTimeMillis()
        prefs.edit(commit = true) {
            types.forEach { putLong(requireNotNull(accountScopedKey("requested_${it.name}")), now) }
        }
    }

    fun finishRefresh(type: MediaType) = setAccountScopedLong("requested_${type.name}", 0L)

    fun getLastSuccessfulLiveRefresh(): Long = getAccountScopedLong("last_successful_live_refresh")
    fun getLastSuccessfulMovieRefresh(): Long = getAccountScopedLong("last_successful_movie_refresh")
    fun getLastSuccessfulSeriesRefresh(): Long = getAccountScopedLong("last_successful_series_refresh")
    fun getLastSuccessfulEpgRefresh(): Long = getAccountScopedLong("last_successful_epg_refresh")

    fun markLiveRefreshSuccessful(timestamp: Long = System.currentTimeMillis()) =
        setAccountScopedLong("last_successful_live_refresh", timestamp)

    fun markMovieRefreshSuccessful(timestamp: Long = System.currentTimeMillis()) =
        setAccountScopedLong("last_successful_movie_refresh", timestamp)

    fun markSeriesRefreshSuccessful(timestamp: Long = System.currentTimeMillis()) =
        setAccountScopedLong("last_successful_series_refresh", timestamp)

    fun isCatalogOwnedByCurrentAccount(): Boolean =
        currentAccountFingerprint()?.let { it == prefs.getString("catalog_owner_fingerprint", null) } == true

    fun markSyncSelectionComplete(selection: Map<MediaType, Set<String>>) = synchronized(sessionLock) {
        if (!isCurrent() || selection != MediaType.entries.associateWith(::getSyncCategories)) return@synchronized
        currentAccountFingerprint()?.let { fingerprint ->
            prefs.edit {
                putString("catalog_owner_fingerprint", fingerprint)
                putBoolean("sync_selection_pending", false)
            }
        }
    }

    fun getEpgScopeFingerprint(): String? =
        accountScopedKey("epg_scope_fingerprint")?.let { prefs.getString(it, null) }

    fun markEpgRefreshSuccessful(scopeFingerprint: String, timestamp: Long = System.currentTimeMillis()) {
        val timestampKey = accountScopedKey("last_successful_epg_refresh") ?: return
        val scopeKey = accountScopedKey("epg_scope_fingerprint") ?: return
        prefs.edit {
            putLong(timestampKey, timestamp)
            putString(scopeKey, scopeFingerprint)
        }
    }

    fun saveSubtitlePreference(streamId: Int, language: String?) {
        prefs.edit {
            if (language == null) {
                remove("sub_$streamId")
            } else {
                putString("sub_$streamId", language)
            }
        }
    }

    fun getSubtitlePreference(streamId: Int): String? {
        return prefs.getString("sub_$streamId", null)
    }

    // Earlier numeric / type-only keys cannot prove identity. Leave them untouched
    // in the original encrypted file, outside the v2 playback namespace.
    fun savePlaybackPosition(mediaId: String, position: Long, duration: Long = 0L) {
        if (!isCurrent() || !mediaId.startsWith("v2-")) return
        prefs.edit {
            putLong("pos_$mediaId", position)
            if (duration > 0) putLong("duration_$mediaId", duration)
        }
    }

    fun getPlaybackPosition(mediaId: String): Long =
        if (mediaId.startsWith("v2-")) prefs.getLong("pos_$mediaId", 0L) else 0L

    fun getPlaybackDuration(mediaId: String): Long =
        if (mediaId.startsWith("v2-")) prefs.getLong("duration_$mediaId", 0L) else 0L

    fun clearPlaybackPosition(mediaId: String) {
        if (!isCurrent() || !mediaId.startsWith("v2-")) return
        prefs.edit {
            remove("pos_$mediaId")
            remove("duration_$mediaId")
        }
    }

    fun setBufferSize(ms: Int) {
        prefs.edit { putInt("buffer_size", ms) }
    }

    fun getBufferSize(): Int {
        return prefs.getInt("buffer_size", 5000)
    }

    fun setAutoPlayNext(enabled: Boolean) {
        prefs.edit { putBoolean("auto_play_next", enabled) }
    }

    fun getAutoPlayNext(): Boolean {
        // Vi sätter standardvärdet till true om inget är sparat
        if (!prefs.contains("auto_play_next")) {
            prefs.edit { putBoolean("auto_play_next", true) }
            return true
        }
        return prefs.getBoolean("auto_play_next", true)
    }

    fun setUseExternalSwedishEpg(enabled: Boolean) {
        prefs.edit { putBoolean("use_external_se_epg", enabled) }
    }

    fun getUseExternalSwedishEpg(): Boolean {
        return prefs.getBoolean("use_external_se_epg", false)
    }

    fun setShowPlaybackDetails(enabled: Boolean) {
        prefs.edit { putBoolean("show_playback_details", enabled) }
    }

    fun getShowPlaybackDetails(): Boolean = prefs.getBoolean("show_playback_details", false)

    var pauseForControls: Boolean
        get() = prefs.getBoolean("pause_for_controls", false)
        set(value) { prefs.edit { putBoolean("pause_for_controls", value) } }

    fun setUseTunneling(enabled: Boolean) {
        prefs.edit { putBoolean("use_tunneling", enabled) }
    }

    fun getUseTunneling(): Boolean {
        return prefs.getBoolean("use_tunneling", false)
    }

    fun setUseLocalPicons(enabled: Boolean) {
        prefs.edit { putBoolean("use_local_picons", enabled) }
    }

    fun getUseLocalPicons(): Boolean = prefs.getBoolean("use_local_picons", false)

    fun setMetadataSource(source: MetadataSource) {
        prefs.edit { putString("metadata_source", source.name) }
    }

    fun getMetadataSource(): MetadataSource =
        MetadataSource.fromStoredValue(prefs.getString("metadata_source", null))

    fun hasSyncSelection(): Boolean = prefs.getBoolean("sync_selection_configured", false)

    fun getSyncCategories(type: com.example.mmtv.model.MediaType): Set<String> =
        prefs.getStringSet("sync_categories_${type.name}", emptySet())?.toSet() ?: emptySet()

    fun saveSyncSelection(selection: Map<MediaType, Set<String>>) = synchronized(sessionLock) {
        if (!isCurrent()) return@synchronized
        prefs.edit(commit = true) {
            selection.forEach { (type, ids) -> putStringSet("sync_categories_${type.name}", ids) }
            putBoolean("sync_selection_configured", true)
            putBoolean("sync_selection_pending", true)
        }
    }

    fun isSyncSelectionPending(): Boolean = prefs.getBoolean("sync_selection_pending", false)

    fun setSyncOnlyLive(enabled: Boolean) {
        prefs.edit { putBoolean("sync_only_live", enabled) }
    }

    fun getSyncOnlyLive(): Boolean {
        return prefs.getBoolean("sync_only_live", true)
    }

    fun setTvMode(enabled: Boolean) {
        prefs.edit { putBoolean("tv_mode", enabled) }
    }

    fun getTvMode(): Boolean {
        // Vi sätter standardvärdet till true (TV-läge)
        return prefs.getBoolean("tv_mode", true)
    }

    fun getLastEpisodeId(media: MediaSource, episodes: List<Episode>): String? {
        val key = prefs.getString("last_v2_${media.identity().key()}", null) ?: return null
        return episodes.singleOrNull { media.playbackKey(it) == key }?.id
    }

    fun addToHistory(media: MediaSource, episode: Episode? = null) {
        if (!isCurrent()) return
        val identity = media.identity()
        if (!identity.usable()) return
        val history = getHistory().toMutableList()
        val item = if (episode != null) {
            media.copy(title = "${identity.title} - ${episode.title}", catalogTitle = identity.title)
        } else media
        history.removeAll { it.identity() == identity }
        history.add(0, item)
        prefs.edit {
            putString("watch_history", gson.toJson(history.take(50)))
            if (episode != null) media.playbackKey(episode)?.let { key ->
                putString("last_v2_${identity.key()}", key)
                putString("ref_$key", gson.toJson(EpisodeRef(identity.key(), requireNotNull(episode.title),
                    episode.seasonNumber, episode.episodeNumber)))
            }
        }
    }

    fun getHistory(): List<MediaSource> {
        val json = prefs.getString("watch_history", null) ?: return emptyList()
        return try {
            gson.fromJson(json, object : TypeToken<List<MediaSource>>() {}.type)
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun clearHistory() {
        prefs.edit {
            remove("watch_history")
        }
    }

    fun logout() = synchronized(sessionLock) {
        if (!isCurrent()) return@synchronized
        activeSyncs.toList().forEach { it.cancel() }
        ProviderTraffic.interruptGuide()
        ApiClient.clear()
        global.edit(commit = true) {
            putLong("session_generation", generation + 1)
            remove("host")
            remove("user")
            remove("pass")
            remove("is_logged_in")
        }
    }
}
