package com.example.mmtv.repository

import android.util.Log
import com.example.mmtv.api.EpgParser
import com.example.mmtv.api.ProviderTraffic
import com.example.mmtv.api.SessionManager
import com.example.mmtv.api.SwedishXmlTv
import com.example.mmtv.model.EpgListing
import com.google.gson.Gson
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

private const val TAG = "MMTVSwedishEPG"
private const val DAY = 86_400_000L
private const val BACKOFF = 900_000L
private val json = Gson()

// External rows never enter the provider's table or its freshness checks.
internal fun supplementGuide(
    key: String, primary: List<EpgListing>, extra: List<EpgListing>, now: Long, end: Long
): List<EpgListing> {
    if (extra.isEmpty() || primary.any { (it.startTimestamp ?: Long.MAX_VALUE) <= now &&
            (it.stopTimestamp ?: 0) > now }) return primary
    val additions = mutableListOf<EpgListing>()
    var previousEnd = Long.MIN_VALUE
    for (row in extra) {
        var start = row.startTimestamp ?: continue
        var stop = row.stopTimestamp ?: continue
        if (stop <= now || start >= end || start >= stop || start < previousEnd) continue
        for (original in primary) {
            val a = original.startTimestamp ?: continue
            val b = original.stopTimestamp ?: continue
            if (a >= stop || b <= start) continue
            // Only keep the uncovered part of a programme spanning the current gap.
            if (start <= now && now < stop && a > now) stop = a
            else if (b <= now) start = b
            else { stop = start; break }
        }
        if (stop <= start) continue
        additions.add(row.copy(epgId = key, startTimestamp = start, stopTimestamp = stop))
        previousEnd = stop
    }
    return if (additions.isEmpty()) primary else (primary + additions).sortedBy { it.startTimestamp }
}

private val qualityTags = Regex("(?i)\\b(FHD|UHD|HD|4K|SD|RAW|HEVC|H265|50FPS|1080P|720P|BACKUP|ALT)\\b")
private val brackets = Regex("\\(.*?\\)|\\[.*?]")
private val country = Regex("(?i)^([a-z]{2,3})\\s*[:|_-]")

internal class SwedishChannels(entries: List<Pair<String, String>>) {
    private val ids = HashMap<String, Int>()
    private val names = HashMap<String, Int>()
    val size = entries.size

    private fun canonical(value: String): String {
        val name = value.trim().removePrefix("- ").replace(brackets, " ").replace(qualityTags, " ")
        return when (val clean = normalizeEpgChannelName(name.trim())) {
            "BARNKANALEN", "SVTBARN", "SVTBARNKANALEN" -> "SVTBSVT24"
            "SJUAN7" -> "SJUAN"
            else -> clean
        }
    }

    init {
        entries.forEachIndexed { index, (id, name) ->
            ids[id.lowercase()] = index
            for (alias in listOf(canonical(id.substringBeforeLast(".se")), canonical(name))) {
                if (alias.isNotEmpty()) names[alias] = if (names.getOrDefault(alias, index) == index) index else -1
            }
        }
    }

    fun match(id: String?, title: String): Int? {
        val raw = id.orEmpty().trim().lowercase()
        ids[raw]?.let { return it }
        val prefix = country.find(title.trim())?.groupValues?.get(1)?.uppercase()
        if (prefix != null && prefix !in setOf("SE", "SWE", "VIP")) return null
        return names[canonical(raw.removeSuffix(".se"))]?.takeIf { it >= 0 }
            ?: names[canonical(title)]?.takeIf { it >= 0 }
    }
}

// One validated, atomically published XMLTV archive per account. The numeric entries
// let an active player read one small channel without parsing the full feed.
internal class SwedishArchive(private val file: File, private val clock: () -> Long = System::currentTimeMillis) {
    private companion object {
        // Also serialize publishers from overlapping repository instances.
        val lock = Mutex()
    }
    private val retry = File(file.path + ".retry")
    private var index: SwedishChannels? = null
    private var stamp = -1L
    private val rows = object : LinkedHashMap<Int, List<EpgListing>>(12, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, List<EpgListing>>?) = size > 12
    }

    fun fresh(now: Long) = file.isFile && now - file.lastModified() in 0 until DAY
    fun coolingDown(now: Long) = retry.isFile && now - retry.lastModified() in 0 until BACKOFF

    suspend fun refresh(write: suspend (File) -> Unit): Boolean = lock.withLock {
        val now = clock()
        if (fresh(now) || coolingDown(now)) return@withLock false
        val temporary = File.createTempFile("se-guide", ".tmp", file.parentFile)
        try {
            write(temporary)
            currentCoroutineContext().ensureActive()
            check(temporary.renameTo(file))
            retry.delete()
            true
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            retry.writeText("")
            throw error
        } finally {
            temporary.delete()
        }
    }

    @Synchronized fun channels(): SwedishChannels? {
        if (!file.isFile) return null
        val modified = file.lastModified()
        if (index == null || stamp != modified) {
            val entries = read("channels", Array<Array<String>>::class.java)
            index = SwedishChannels(entries.map { it[0] to it[1] })
            rows.clear()
            stamp = modified
        }
        return index
    }

    @Synchronized fun listings(key: String, title: String): List<EpgListing> {
        val id = channels()?.match(key, title) ?: return emptyList()
        return rows.getOrPut(id) { read(id.toString(), Array<EpgListing>::class.java).asList() }
    }

    private fun <T> read(name: String, type: Class<T>): T = ZipFile(file).use { zip ->
        zip.getInputStream(requireNotNull(zip.getEntry(name))).bufferedReader().use { json.fromJson(it, type) }
    }
}

internal suspend fun indexSwedishXml(xml: File, output: File, now: Long) {
    val channels = linkedMapOf<String, String>()
    val programmes = mutableMapOf<String, MutableList<EpgListing>>()
    val job = currentCoroutineContext()
    xml.inputStream().buffered().use { input ->
        EpgParser().parseStreaming(input,
            onChannelParsed = { id, name, _ ->
                job.ensureActive()
                if (id.isNotBlank()) channels[id] = name.orEmpty()
            },
            onProgrammeParsed = { id, row ->
                job.ensureActive()
                val start = row.startTimestamp ?: 0
                val stop = row.stopTimestamp ?: 0
                if (start > 0 && stop > start && stop > now && start < now + 7 * 86400 &&
                    !row.title.isNullOrBlank()) programmes.getOrPut(id) { mutableListOf() }.add(row)
            })
    }
    check(channels.keys.any { it in programmes })
    ZipOutputStream(output.outputStream().buffered()).use { zip ->
        fun entry(name: String, data: Any) {
            job.ensureActive()
            zip.putNextEntry(ZipEntry(name))
            zip.write(json.toJson(data).toByteArray())
            zip.closeEntry()
        }
        entry("channels", channels.map { listOf(it.key, it.value) })
        channels.keys.forEachIndexed { index, id ->
            entry(index.toString(), programmes[id].orEmpty().sortedBy { it.startTimestamp })
        }
    }
}

internal class SwedishGuide(private val session: SessionManager, private val directory: File) {
    private val cache = SwedishArchive(File(directory, "swedish_${requireNotNull(session.accountId)}.zip"))
    private var loading: Deferred<Unit>? = null
    private var loggedHit = false
    private val matches = mutableSetOf<String>()
    private var added = 0

    // A row leaving composition must not restart the same download in the next row.
    @Synchronized private fun pending(): Deferred<Unit> {
        loading?.takeIf { !it.isCompleted }?.let { return it }
        return CoroutineScope(Dispatchers.IO).async {
            session.trackSync()
            if (ProviderTraffic.playing() || !session.isCurrent()) return@async
            try {
                val downloaded = cache.refresh { output ->
                    val xml = File.createTempFile("se-guide", ".xml", directory)
                    try {
                        SwedishXmlTv.download(xml)
                        currentCoroutineContext().ensureActive()
                        indexSwedishXml(xml, output, System.currentTimeMillis() / 1000)
                        if (!session.isCurrent() || !session.getUseExternalSwedishEpg()) throw CancellationException()
                    } finally {
                        xml.delete()
                    }
                }
                if (downloaded) Log.i(TAG, "fetch=success channels=${cache.channels()?.size}")
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                Log.w(TAG, "fetch=failed")
            }
        }.also { loading = it }
    }

    suspend fun prepare(): Boolean {
        val now = System.currentTimeMillis()
        if (!session.isCurrent() || !session.getUseExternalSwedishEpg()) return false
        val reuse = cache.fresh(now) || cache.coolingDown(now) || ProviderTraffic.playing()
        if (!reuse) {
            try { pending().await() } catch (_: CancellationException) { currentCoroutineContext().ensureActive() }
        }
        if (!session.isCurrent() || !session.getUseExternalSwedishEpg()) return false
        val channels = try { cache.channels() } catch (_: Exception) { null } ?: return false
        synchronized(this) {
            if (reuse && !loggedHit) {
                loggedHit = true
                Log.i(TAG, "cache=hit channels=${channels.size}")
            }
        }
        return true
    }

    suspend fun fill(key: String, title: String, primary: List<EpgListing>): List<EpgListing> {
        val now = System.currentTimeMillis() / 1000
        if (primary.any { (it.startTimestamp ?: Long.MAX_VALUE) <= now && (it.stopTimestamp ?: 0) > now }) return primary
        return try {
            if (!prepare()) return primary
            val extra = cache.listings(key, title)
            val result = supplementGuide(key, primary, extra, now, now + 48 * 3600)
            synchronized(this) {
                if (extra.isNotEmpty() && matches.add(key)) {
                    added += result.size - primary.size
                    if (matches.size.countOneBits() == 1) Log.i(TAG, "matched=${matches.size} added=$added")
                }
            }
            result
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            primary
        }
    }
}
