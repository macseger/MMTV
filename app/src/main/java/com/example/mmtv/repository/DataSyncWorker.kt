package com.example.mmtv.repository

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.mmtv.api.ApiClient
import com.example.mmtv.api.ProviderStop
import com.example.mmtv.api.ProviderTraffic
import com.example.mmtv.api.SessionManager
import com.example.mmtv.database.MediaDatabase
import com.example.mmtv.util.StartupDiagnostics
import kotlinx.coroutines.withContext

class DataSyncWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(StartupDiagnostics.Trigger("worker:$id")) {
        StartupDiagnostics.timed("worker", "work_id=$id attempt=$runAttemptCount") {
            val context = applicationContext
            val sessionManager = SessionManager(context)
            StartupDiagnostics.event("worker_state", "pending=${sessionManager.isSyncSelectionPending()} selection=${sessionManager.hasSyncSelection()}")
            if (!sessionManager.hasSyncSelection()) {
                StartupDiagnostics.event("worker_skip", "reason=no_selection")
                return@withContext Result.success()
            }
            val loginInfo = sessionManager.getLogin() ?: run {
                StartupDiagnostics.event("worker_skip", "reason=no_login")
                return@withContext Result.success()
            }

            val (host, user, pass) = loginInfo
            if (ProviderTraffic.playing() || ProviderTraffic.limited(host)) return@withContext Result.success()
            val database = MediaDatabase.getDatabase(context, sessionManager.storageSuffix)
            if (!database.syncMutex.tryLock()) return@withContext Result.success()
            try {
                resumableSync(sessionManager::isCurrent, ProviderTraffic::playing,
                    { ProviderTraffic.cooldown(host) }, sessionManager::trackSync) {
                    val repository = MediaRepository(database.mediaDao(), context, sessionManager, database.catalogProgress)
                    if (!repository.needsLibrarySync()) return@resumableSync Result.success()
                    val authApi = ApiClient.getClient(host, requireNotNull(sessionManager.accountId),
                        sessionManager.userAgent(), login = true)
                    val info = authApi.login(user, pass).userInfo
                    if (ApiClient.accountError(info) != null) {
                        Log.w("DataSyncWorker", "Account rejected, skipping this period")
                        return@resumableSync Result.failure()
                    }
                    val library = repository.syncLibrary(user, pass)
                    when {
                        library.isCompleteSuccess -> Result.success()
                        ImportIssue.TRANSPORT in library.issues -> retryTransient()
                        else -> Result.failure()
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: ProviderStop) {
                Result.failure()
            } catch (e: retrofit2.HttpException) {
                if (e.code() in listOf(408, 425)) retryTransient() else Result.failure()
            } catch (_: java.io.IOException) {
                retryTransient()
            } catch (e: Exception) {
                Log.w("DataSyncWorker", "Sync stopped: ${e.javaClass.simpleName}")
                Result.failure()
            } finally {
                database.syncMutex.unlock()
            }
        }
    }

    private fun retryTransient() = if (runAttemptCount < 1 && !ProviderTraffic.playing()) Result.retry() else Result.failure()
}
