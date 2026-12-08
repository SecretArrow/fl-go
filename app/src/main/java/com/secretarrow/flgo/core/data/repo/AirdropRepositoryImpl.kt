package com.secretarrow.flgo.core.data.repo

import android.content.Context
import com.secretarrow.flgo.core.data.db.TaskStateDao
import com.secretarrow.flgo.core.data.db.TaskStateEntity
import com.secretarrow.flgo.core.data.model.AirdropTask
import com.secretarrow.flgo.core.data.model.TaskCategory
import com.secretarrow.flgo.core.data.model.TaskDifficulty
import com.secretarrow.flgo.core.data.model.TaskLink
import com.secretarrow.flgo.core.data.model.TaskState
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * [AirdropRepository] with the task catalog bundled in assets/tasks.json and
 * per-task progress stored in the Room database ([TaskStateDao]) — structured
 * local data that survives process death and updates.
 *
 * The catalog is loaded from assets exactly once (mutex + cache); a read or
 * parse failure degrades silently to an empty catalog so the UI can still show
 * progress and rules while offline or after a bad bundle.
 */
@Singleton
class AirdropRepositoryImpl
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val taskStateDao: TaskStateDao,
    ) : AirdropRepository {
        private val tasksMutex = Mutex()

        @Volatile
        private var tasksCache: List<AirdropTask>? = null

        override val tasks: Flow<List<AirdropTask>> = flow { emit(loadTasksOnce()) }

        override val progress: Flow<Map<String, TaskState>> =
            taskStateDao
                .observeAll()
                .catch { emit(emptyList()) }
                .map { rows ->
                    rows.associate { it.taskId to TaskState(taskId = it.taskId, done = it.done, doneAtEpochMs = it.doneAtEpochMs) }
                }

        override fun taskWithProgress(): Flow<List<Pair<AirdropTask, TaskState>>> =
            combine(tasks, progress) { catalog, progressMap ->
                catalog.map { task ->
                    task to progressMap.getOrElse(task.id) { TaskState(taskId = task.id, done = false) }
                }
            }

        override suspend fun setDone(
            taskId: String,
            done: Boolean,
        ) {
            // Undone tasks disappear from the progress map (absent = pending),
            // matching the contract the ViewModels and the AI context rely on.
            if (done) {
                taskStateDao.upsert(
                    TaskStateEntity(
                        taskId = taskId,
                        done = true,
                        doneAtEpochMs = System.currentTimeMillis(),
                    ),
                )
            } else {
                taskStateDao.delete(taskId)
            }
        }

        override suspend fun doneCount(): Int = taskStateDao.doneCount()

        private suspend fun loadTasksOnce(): List<AirdropTask> {
            tasksCache?.let { return it }
            return tasksMutex.withLock {
                tasksCache ?: loadTasksFromAssets().also { tasksCache = it }
            }
        }

        /** Reads assets/tasks.json on the IO dispatcher; failures degrade to emptyList. */
        private suspend fun loadTasksFromAssets(): List<AirdropTask> =
            withContext(Dispatchers.IO) {
                runCatching {
                    val raw =
                        context.assets
                            .open(TASKS_ASSET)
                            .bufferedReader()
                            .use { it.readText() }
                    json.decodeFromString<TasksFile>(raw).tasks.map { it.toTask() }
                }.getOrDefault(emptyList())
            }

        companion object {
            private const val TASKS_ASSET = "tasks.json"
            private val json = Json { ignoreUnknownKeys = true }
        }
    }

// ---------------------------------------------------------------------------
// Wire format of assets/tasks.json
// ---------------------------------------------------------------------------

@Serializable
private data class TaskLinkFile(
    val label: String = "",
    val url: String = "",
)

@Serializable
private data class TaskFile(
    val id: String,
    val category: String = "Setup",
    val title: String = "",
    val description: String = "",
    val detail: String? = null,
    val links: List<TaskLinkFile> = emptyList(),
    val difficulty: String = "Easy",
) {
    fun toTask() =
        AirdropTask(
            id = id,
            // Category strings are exactly "Setup" / "Daily" / "Advanced" / "Safety".
            category = runCatching { TaskCategory.valueOf(category) }.getOrDefault(TaskCategory.Setup),
            title = title,
            description = description,
            detail = detail,
            links =
                links
                    .filter { it.label.isNotBlank() && it.url.isNotBlank() }
                    .map { TaskLink(label = it.label, url = it.url) },
            difficulty = runCatching { TaskDifficulty.valueOf(difficulty) }.getOrDefault(TaskDifficulty.Easy),
        )
}

@Serializable
private data class TasksFile(
    val updatedAt: String? = null,
    val tasks: List<TaskFile> = emptyList(),
)
