package dev.herdwatch.ui

import androidx.lifecycle.ViewModelStore
import dev.herdwatch.data.FakeHostConnection
import dev.herdwatch.data.HerdRepository
import dev.herdwatch.data.PreferencesStore
import dev.herdwatch.data.RepositoryPreferences
import dev.herdwatch.i18n.TestStrings
import dev.herdwatch.model.Agent
import dev.herdwatch.model.AgentStatus
import dev.herdwatch.model.HerdStructure
import dev.herdwatch.model.HostConfig
import dev.herdwatch.model.PaneScroll
import dev.herdwatch.model.PaneText
import dev.herdwatch.ssh.HostConnection
import dev.herdwatch.ssh.Snapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ScrollbackLoadTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        TestStrings.install()
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun agent() = Agent(
        "h", "local", "p", "task", "claude", AgentStatus.WAITING,
        cwd = null, workspaceLabel = null, stateChangeSeq = 1,
        completionSeq = 0, focused = false, rawStatus = "blocked",
    )

    @Test
    fun `load more pages the pane scrollback and restores the original offset`() = runTest(dispatcher.scheduler) {
        val host = HostConfig("h", "local", "localhost", user = "test", fingerprint = "SHA256:test")
        val agent = agent()
        val prefs = RepositoryPreferences().apply { store.save(listOf(host)) }
        val base = FakeHostConnection(host, Snapshot("test", 1, listOf(agent), HerdStructure()))
        val total = 100
        val viewport = 10
        val maxOffset = total - viewport
        var offset = 0
        var restored = false
        fun rowsFor(offsetFromBottom: Int, count: Int): String {
            val bottomDistanceTop = offsetFromBottom + count - 1
            val oldestAbs = total - 1 - bottomDistanceTop
            val newestAbs = total - 1 - offsetFromBottom
            return (oldestAbs..newestAbs).joinToString("\n") { "line-$it" }
        }
        val client = object : HostConnection by base {
            override suspend fun readPane(paneId: String, lines: Int, source: String): PaneText {
                if (source == "visible") {
                    assertTrue(offset > 0)
                    return PaneText(rowsFor(offset, viewport), 1, false)
                }
                // recent is capped like the real host: only the tail is returned.
                return PaneText(rowsFor(0, 20), 1, true)
            }

            override suspend fun paneScroll(paneId: String): PaneScroll =
                PaneScroll(offset, maxOffset, viewport)

            override suspend fun scrollPane(paneId: String, offsetFromBottom: Int): PaneScroll {
                offset = offsetFromBottom.coerceIn(0, maxOffset)
                if (offset == 0) restored = true
                return PaneScroll(offset, maxOffset, viewport)
            }
        }
        val repo = HerdRepository(prefs.store, { client }, backgroundScope, dispatcher)
        val models = ViewModelStore()
        val vm = AppViewModel(repo, PreferencesStore.inMemory())
        models.put("vm", vm)
        try {
            runCurrent()
            vm.openAgent(agent)
            runCurrent()
            assertFalse(vm.ui.value.detail.text.contains("\nline-79"))
            assertTrue(vm.ui.value.detail.text.startsWith("line-80\n"))

            vm.loadMoreHistory()
            repeat(20) { runCurrent() }

            val lines = vm.ui.value.detail.text.split('\n')
            assertEquals((0 until total).map { "line-$it" }, lines)
            assertTrue(vm.ui.value.detail.historyEnded)
            assertFalse(vm.ui.value.detail.historyFailed)
            assertTrue("scroll position must be restored", restored)
        } finally {
            models.clear()
        }
    }
}
