package com.davidhayesbc.cocktails.android.catalogue

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.davidhayesbc.cocktails.android.product.AndroidCredentialStore
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit

private const val WORK = "private-recipe-updates"
private val updateLock = Any()

internal data class UpdateState(
    val connected: Boolean, val daily: Boolean, val lastAttempt: Long, val status: SyncStatus?,
)

/** Serializes worker and foreground writes. Ordinary offline reads never wait on the network. */
internal class CatalogueUpdates(
    context: Context,
    val store: CatalogueStore = CatalogueStore(File(context.noBackupFilesDir, "recipe-catalogue")),
    private val feed: (String) -> CatalogueFeed = { GitHubCatalogueFeed(it) },
    private val preferencesName: String = WORK,
) {
    private val app = context.applicationContext
    private val preferences = app.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    private val credential = AndroidCredentialStore(
        app, preferencesName + "-access", "github", "com.davidhayesbc.cocktails.$preferencesName.v1",
    )

    fun state() = UpdateState(
        credential.hasSavedValue(), preferences.getBoolean("daily", false),
        preferences.getLong("checked", 0), SyncStatus.values().find { it.name == preferences.getString("status", null) },
    )

    fun check(newToken: String? = null, daily: Boolean = false, background: Boolean = false): SyncStatus? =
        synchronized(updateLock) {
            if (background && !state().daily) return@synchronized null
            val result = try {
                val token = newToken?.trim() ?: credential.readValue()
                if (token == null || !token.startsWith("github_pat_") || token.length !in 12..4096 ||
                    token.any { it.code !in 33..126 }) throw FeedError(SyncStatus.ACCESS)
                val (outcome, runId) = refreshCatalogue(store, feed(token), preferences.getLong("run", 0))
                preferences.edit().putLong("run", runId).apply()
                if (newToken != null) {
                    if (!credential.saveValue(token)) throw FeedError(SyncStatus.STORAGE)
                    setDaily(daily)
                }
                outcome
            } catch (error: FeedError) {
                error.status
            } catch (_: IOException) {
                SyncStatus.NETWORK
            } catch (_: Exception) {
                // Never log headers, redirect URLs, tokens or upstream response bodies.
                SyncStatus.INVALID
            }
            preferences.edit().putLong("checked", System.currentTimeMillis()).putString("status", result.name).apply()
            result
        }

    fun setDaily(enabled: Boolean) = synchronized(updateLock) {
        val manager = WorkManager.getInstance(app)
        if (enabled) {
            kotlin.check(credential.hasSavedValue())
            val request = PeriodicWorkRequestBuilder<CatalogueUpdateWorker>(24, TimeUnit.HOURS)
                .setInitialDelay(24, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            manager.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, request)
        } else {
            manager.cancelUniqueWork(WORK)
        }
        preferences.edit().putBoolean("daily", enabled).apply()
    }

    fun disconnect() = synchronized(updateLock) {
        setDaily(false)
        preferences.edit().clear().apply()
        kotlin.check(credential.clearValue())
    }

    fun remove() = synchronized(updateLock) {
        disconnect()
        store.remove()
    }

    fun importZip(input: InputStream): RecipeIndex = synchronized(updateLock) {
        val index = store.install(input)
        if (state().daily) setDaily(false)
        preferences.edit().remove("checked").remove("status").apply()
        index
    }
}

internal class CatalogueUpdateWorker(context: Context, parameters: WorkerParameters) : Worker(context, parameters) {
    override fun doWork(): Result {
        val result = CatalogueUpdates(applicationContext).check(background = true)
        return if (result == SyncStatus.NETWORK && runAttemptCount < 2) Result.retry() else Result.success()
    }
}
