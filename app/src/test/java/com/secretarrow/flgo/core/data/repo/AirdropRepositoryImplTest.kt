package com.secretarrow.flgo.core.data.repo

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.secretarrow.flgo.core.data.model.TaskCategory
import com.secretarrow.flgo.core.data.model.TaskDifficulty
import com.secretarrow.flgo.testing.FakeTaskStateDao
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * [AirdropRepositoryImpl] with the real bundled tasks.json asset and a fresh
 * file-backed Preferences DataStore per test.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AirdropRepositoryImplTest {
    private lateinit var repo: AirdropRepositoryImpl

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        repo = AirdropRepositoryImpl(context, FakeTaskStateDao())
    }

    @Test
    fun `loads all twenty-seven tasks from the bundled catalog`() =
        runTest {
            val tasks = repo.tasks.first()

            assertEquals(27, tasks.size)
            assertEquals("create-wallet", tasks.first().id)
            assertEquals(TaskCategory.Setup, tasks.first().category)
        }

    @Test
    fun `catalog groups tasks into the four known categories`() =
        runTest {
            val tasks = repo.tasks.first()
            val byCategory =
                tasks
                    .groupingBy { it.category }
                    .eachCount()

            assertEquals(8, byCategory[TaskCategory.Setup])
            assertEquals(6, byCategory[TaskCategory.Daily])
            assertEquals(7, byCategory[TaskCategory.Advanced])
            assertEquals(6, byCategory[TaskCategory.Safety])
            // Sentinel tasks of the refreshed catalog land in the right buckets.
            assertEquals(TaskCategory.Setup, tasks.first { it.id == "batch-wallet-setup" }.category)
            assertEquals(TaskCategory.Daily, tasks.first { it.id == "signed-faucet-claim" }.category)
            assertEquals(TaskCategory.Advanced, tasks.first { it.id == "track-activation-block" }.category)
            assertEquals(TaskCategory.Advanced, tasks.first { it.id == "free-broker-no-vouchers" }.category)
            assertEquals(TaskCategory.Safety, tasks.first { it.id == "review-ip-limits" }.category)
        }

    @Test
    fun `catalog parses links and difficulty`() =
        runTest {
            val claimTask = repo.tasks.first().first { it.id == "first-faucet-claim" }

            assertEquals(1, claimTask.links.size)
            assertEquals("Open the official faucet", claimTask.links.single().label)
            assertEquals("https://faucet.flop.network", claimTask.links.single().url)
            assertEquals(TaskDifficulty.Easy, claimTask.difficulty)
        }

    @Test
    fun `setDone persists progress and doneCount follows`() =
        runTest {
            assertEquals(0, repo.doneCount())

            repo.setDone("create-wallet", true)
            repo.setDone("understand-planck", true)

            assertEquals(2, repo.doneCount())
            val progress = repo.progress.first()
            assertTrue(progress.getValue("create-wallet").done)
            assertNotNull(progress.getValue("create-wallet").doneAtEpochMs)
            assertTrue(progress.getValue("understand-planck").done)
        }

    @Test
    fun `setDone false removes the entry again`() =
        runTest {
            repo.setDone("create-wallet", true)
            repo.setDone("create-wallet", false)

            assertEquals(0, repo.doneCount())
            assertFalse(repo.progress.first().containsKey("create-wallet"))
        }

    @Test
    fun `taskWithProgress pairs every catalog task with a default pending state`() =
        runTest {
            repo.setDone("check-stats", true)

            val pairs = repo.taskWithProgress().first()

            assertEquals(27, pairs.size)
            val (task, state) = pairs.first { it.first.id == "check-stats" }
            assertEquals(task.id, state.taskId)
            assertTrue(state.done)
            val (otherTask, otherState) = pairs.first { it.first.id == "daily-faucet" }
            assertEquals(otherTask.id, otherState.taskId)
            assertFalse(otherState.done)
            assertEquals(null, otherState.doneAtEpochMs)
        }
}
