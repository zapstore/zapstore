package dev.zapstore.app.screens

import dev.zapstore.app.catalog.AvailableUpdate
import dev.zapstore.app.catalog.app
import dev.zapstore.app.install.InstallTask
import dev.zapstore.app.install.TaskPhase
import org.junit.Assert.assertEquals
import org.junit.Test

class UpdateAllTest {
    @Test
    fun startableKeepsAutomaticAndManualGroupsSeparate() {
        val state = UpdatesUiState(
            updates = listOf(update("dev.auto1"), update("dev.auto2")),
            manualUpdates = listOf(update("dev.manual1"), update("dev.manual2")),
        )

        assertEquals(listOf("dev.auto1", "dev.auto2"), state.startable(UpdateGroup.Automatic).map { it.app.appId })
        assertEquals(listOf("dev.manual1", "dev.manual2"), state.startable(UpdateGroup.Manual).map { it.app.appId })
    }

    @Test
    fun startableSkipsBusyDoneAndReinstallTasksWhileRetainingResumableOnes() {
        val updates = listOf(
            update("dev.idle"),
            update("dev.paused"),
            update("dev.ready"),
            update("dev.failed"),
            update("dev.queued"),
            update("dev.downloading"),
            update("dev.verifying"),
            update("dev.installing"),
            update("dev.confirm"),
            update("dev.done"),
            update("dev.reinstall"),
        )
        val state = UpdatesUiState(
            updates = updates,
            tasks = mapOf(
                "dev.paused" to task("dev.paused", TaskPhase.Paused),
                "dev.ready" to task("dev.ready", TaskPhase.Ready),
                "dev.failed" to task("dev.failed", TaskPhase.Failed),
                "dev.queued" to task("dev.queued", TaskPhase.Queued),
                "dev.downloading" to task("dev.downloading", TaskPhase.Downloading),
                "dev.verifying" to task("dev.verifying", TaskPhase.Verifying),
                "dev.installing" to task("dev.installing", TaskPhase.Installing),
                "dev.confirm" to task("dev.confirm", TaskPhase.Confirm),
                "dev.done" to task("dev.done", TaskPhase.Done),
                "dev.reinstall" to task("dev.reinstall", TaskPhase.Failed, needsReinstall = true),
            ),
        )

        assertEquals(
            listOf("dev.idle", "dev.paused", "dev.ready", "dev.failed"),
            state.startable(UpdateGroup.Automatic).map { it.app.appId },
        )
    }

    private fun update(appId: String) = AvailableUpdate(
        app = app(appId, appId, "2.0", 2, certificateHash = "aa"),
        installedVersion = "1.0",
        installedVersionCode = 1,
    )

    private fun task(appId: String, phase: TaskPhase, needsReinstall: Boolean = false) = InstallTask(
        appId = appId,
        hash = "hh",
        phase = phase,
        needsReinstall = needsReinstall,
    )
}
