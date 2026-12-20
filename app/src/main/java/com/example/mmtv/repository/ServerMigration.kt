package com.example.mmtv.repository

import android.content.Context
import com.example.mmtv.api.*
import com.example.mmtv.database.MediaDatabase
import com.example.mmtv.database.MediaEntity
import com.example.mmtv.database.SavedFavorite
import com.example.mmtv.model.ContentIdentity
import com.example.mmtv.model.identity
import com.example.mmtv.model.MediaType
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock

internal class ServerMigration(
    private val context: Context,
    private val source: SessionManager,
    private val database: MediaDatabase
) {
    // All cancellable work runs before the binding commit. The dialog owns the job.
    suspend fun run(
        server: String,
        status: (String) -> Unit,
        choose: ChooseCategories,
        stopPlayer: () -> Unit,
        restart: (Int) -> Unit
    ) {
        val (host, user, pass) = requireNotNull(source.getLogin())
        check(ServerChange.normalize(server) == server)
        status("Verifierar inloggningen…")
        withContext(Dispatchers.IO) {
            source.checkDestination(server)
            ServerChange.verify(server, user, pass, source.userAgent())
        }
        check(source.isCurrent())
        status("Inloggningen godkänd. Kontrollerar valda kategorier och innehåll…")
        stopPlayer()
        source.interruptSyncForServerChange()
        ProviderTraffic.cancelServer(host)
        database.syncMutex.withLock {
            var staged: SessionManager? = null
            var committed = false
            try {
                val unmatched = withContext(Dispatchers.IO) {
                    val next = source.prepareDestination(server)
                    staged = next
                    importCatalog(next, user, pass, choose)
                }
                currentCoroutineContext().ensureActive()
                status("Sparar serverbytet…")
                // No suspension between publication and task replacement.
                source.activate(requireNotNull(staged))
                committed = true
                restart(unmatched)
            } finally {
                if (!committed) withContext(NonCancellable + Dispatchers.IO) {
                    staged?.let { next ->
                        runCatching { next.discardStage() }
                    }
                    ApiClient.clear()
                }
            }
        }
    }

    private suspend fun importCatalog(next: SessionManager, user: String, pass: String, choose: ChooseCategories): Int {
        val old = database.mediaDao()
        val fresh = MediaDatabase.getDatabase(context, next.storageSuffix).mediaDao()
        val repository = MediaRepository(fresh, context, next)
        val plans = MediaType.entries.associateWith { type ->
            val selected = source.getSyncCategories(type)
            if (selected.isEmpty()) return@associateWith CategoryPlan(type, emptyMap(), emptyMap(), emptyMap())
            val names = old.getCategoriesByType(type).mapNotNull { row ->
                row.categoryId?.let { it to row.categoryName }
            }.toMap()
            ServerChange.categoryPlan(type, selected, names,
                repository.getJustCategories(type, user, pass, includeUnselected = true))
        }
        val incomplete = plans.values.filter { it.missing.isNotEmpty() }
        val replacements = if (incomplete.isEmpty()) emptyMap() else withContext(Dispatchers.Main.immediate) {
            choose(incomplete)
        }
        currentCoroutineContext().ensureActive()
        check(source.isCurrent())
        val categories = plans.mapValues { (type, plan) -> plan.resolve(replacements[type].orEmpty()) }
        if (source.hasSyncSelection()) {
            next.saveSyncSelection(categories.mapValues { it.value.values.toSet() })
            if (!repository.syncLibrary(user, pass).isCompleteSuccess)
                throw ChangeRejected("Den nya katalogen kunde inte hämtas fullständigt.")
        }
        val links = mutableMapOf<ContentIdentity, MediaEntity>()
        for ((type, mapping) in categories) {
            for ((before, after) in mapping) {
                currentCoroutineContext().ensureActive()
                val original = old.getMediaByCategoryId(type, before)
                val updated = fresh.getMediaByCategoryId(type, after)
                if (updated.isEmpty()) throw ChangeRejected("En vald kategori saknar innehåll på den nya servern.")
                val matches = ServerChange.matches(original, updated, mapping, manual = before in plans.getValue(type).missing)
                original.forEach { row -> matches[row.id]?.let { links[row.identity()] = it } }
            }
        }
        // Unverified records stay in the original database, never projected onto the new server.
        val saved = old.savedFavorites()
        val transferred = saved.mapNotNull { entry ->
            val target = links[entry.content]
            target?.let { SavedFavorite(it.identity(), entry.favoriteDate) }
        }
        fresh.importFavorites(transferred)
        val unmatched = saved.count { it.content !in links }
        return unmatched + source.transferUserData(next, links)
    }
}
