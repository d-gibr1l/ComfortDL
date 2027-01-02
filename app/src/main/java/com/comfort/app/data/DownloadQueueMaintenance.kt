package com.comfort.app.data

import android.content.Context
import android.net.Uri
import androidx.work.WorkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Orphaned WorkManager job repair and saved-file URI lookup helpers delegated from
 * [DownloadDispatcher].
 */
internal object DownloadQueueMaintenance {

    suspend fun repairOrphanedQueue(context: Context) {
        repairIfJobDead(context, AppDatabase.getDatabase(context).downloadDao().getQueuedOnce())
    }

    suspend fun repairOrphanedRunning(context: Context) {
        repairIfJobDead(context, AppDatabase.getDatabase(context).downloadDao().getRunningOnce())
    }

    private suspend fun repairIfJobDead(context: Context, entities: List<DownloadEntity>) {
        val workManager = WorkManager.getInstance(context)
        // Off the main thread: getWorkInfoById(..).get() blocks, once per row, and this runs from
        // MainActivity's start-up and from Start now / Start at… taps (viewModelScope, Main) — a
        // long queue froze the app there.
        val dead = withContext(Dispatchers.IO) {
            entities.filter { entity ->
                val uuid = entity.workRequestId?.let { runCatching { UUID.fromString(it) }.getOrNull() }
                // No job ever recorded, or WorkManager reports it in a terminal state (CANCELLED from
                // the chain cascade, or FAILED/SUCCEEDED with the DB row never updated to match) — any
                // of those mean this entry's own job is dead and it'll never start on its own. Still
                // ENQUEUED/RUNNING/BLOCKED means it's healthy and must not be touched.
                val info = uuid?.let { runCatching { workManager.getWorkInfoById(it).get() }.getOrNull() }
                info == null || info.state.isFinished
            }
        }
        // forceStart is startNow()'s own marker for "the user explicitly jumped this past the
        // schedule window" — preserve it on repair.
        DownloadDispatcher.enqueueWorkMany(context, dead.map { DownloadDispatcher.Dispatch(it.id, it.url, it.forceStart, setOf(it.status)) })
    }

    suspend fun savedFileUris(context: Context, id: String): Set<Uri> {
        val dao = AppDatabase.getDatabase(context).downloadDao()
        val entity = dao.getById(id) ?: return emptySet()
        val main = if (entity.isAudio) entity.mediaUri else (entity.mediaUri ?: entity.thumbnailPath)
        return (dao.savedFiles(id).map { it.uri } + listOfNotNull(main))
            .filter { it.startsWith("content://") }
            .mapTo(LinkedHashSet()) { Uri.parse(it) }
    }

    /** Batched variant of [savedFileUris] for bulk deletes (2 SQL queries per 500 ids instead of 2N). */
    suspend fun savedFileUris(context: Context, ids: Collection<String>): Set<Uri> {
        if (ids.isEmpty()) return emptySet()
        val dao = AppDatabase.getDatabase(context).downloadDao()
        val distinct = ids.distinct()
        val out = LinkedHashSet<Uri>()
        for (chunk in distinct.chunked(500)) {
            val entities = dao.getByIds(chunk)
            val saved = dao.savedFiles(chunk)
            for (s in saved) {
                if (s.uri.startsWith("content://")) out += Uri.parse(s.uri)
            }
            for (entity in entities) {
                val main = if (entity.isAudio) entity.mediaUri else (entity.mediaUri ?: entity.thumbnailPath)
                if (main != null && main.startsWith("content://")) out += Uri.parse(main)
            }
        }
        return out
    }
}
