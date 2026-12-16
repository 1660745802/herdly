package dev.herdwatch.ui

import androidx.lifecycle.ViewModelStore
import dev.herdwatch.data.FakeHostConnection
import dev.herdwatch.data.HerdRepository
import dev.herdwatch.data.PreferencesStore
import dev.herdwatch.data.RepositoryPreferences
import dev.herdwatch.model.AgentStatus
import dev.herdwatch.model.HerdPane
import dev.herdwatch.model.HerdStructure
import dev.herdwatch.model.HerdTab
import dev.herdwatch.model.HerdWorkspace
import dev.herdwatch.model.HostConfig
import dev.herdwatch.ssh.Snapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PaneStreamPolicyTest {
    private val host = HostConfig("h", "local", "localhost", user = "test", fingerprint = "SHA256:test")

    private val structure = HerdStructure(
        workspaces = listOf(HerdWorkspace(id = "w", label = "main", number = 1, focused = true, tabCount = 1, paneCount = 2)),
        tabs = listOf(HerdTab(id = "w:t", workspaceId = "w", label = "main", number = 1, focused = true, paneCount = 2, status = AgentStatus.IDLE)),
        panes = listOf("w:p", "w:q").map {
            HerdPane(
                id = it, terminalId = "term_$it", workspaceId = "w", tabId = "w:t", title = "shell",
                agentKind = null, status = AgentStatus.IDLE, revision = 1, cwd = "/tmp",
                restoreError = null, sessionKind = null, sessionValue = null,
            )
        },
    )

    @Test fun `terminal ownership is automatic and does not leak across pages`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val models = ViewModelStore()
        try {
            val prefs = RepositoryPreferences().apply { store.save(listOf(host)) }
            val client = FakeHostConnection(host, Snapshot("test", 1, emptyList(), structure))
            val vm = AppViewModel(HerdRepository(prefs.store, { client }, backgroundScope, dispatcher), PreferencesStore.inMemory())
            models.put("vm", vm)
            runCurrent()

            vm.openPane(host.id, "w:p")
            runCurrent()
            assertTrue(vm.paneTakeover.value)

            vm.openPane(host.id, "w:q")
            runCurrent()
            assertTrue(vm.paneTakeover.value)

            // The previous pane page is still on the stack, so returning to it owns its input again.
            vm.back()
            runCurrent()
            assertTrue(vm.paneTakeover.value)

            // Leaving the detail screen for the inbox releases the pane.
            vm.back()
            runCurrent()
            assertFalse(vm.paneTakeover.value)
        } finally {
            models.clear()
            Dispatchers.resetMain()
        }
    }

    @Test fun `dead stream redial backs off to a cap`() {
        assertEquals(1_000L, paneStreamRetryDelayMillis(0))
        assertEquals(4_000L, paneStreamRetryDelayMillis(2))
        assertEquals(30_000L, paneStreamRetryDelayMillis(50))
    }

    @Test fun `eviction prefers an ended session over an older live one`() {
        val ended = setOf("b")
        assertEquals("b", pickEvictionVictim(listOf("a", "b", "c"), keep = "d") { it in ended })
        assertEquals("a", pickEvictionVictim(listOf("a", "b", "c"), keep = "d") { false })
        assertEquals("b", pickEvictionVictim(listOf("a", "b"), keep = "a") { false })
        assertNull(pickEvictionVictim(listOf("a"), keep = "a") { true })
    }
}
