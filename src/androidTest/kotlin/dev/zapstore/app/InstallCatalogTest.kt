package dev.zapstore.app

import android.os.ParcelFileDescriptor
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Installs one catalog app through the system installer.
 * The debug build's catalog has to contain [APP_ID]: the production relay, or a bundle from
 * `infra/fixtures` passed as `-PcatalogBundle`. The APK is downloaded from the asset URL.
 *
 * It needs a device with network access and changes what is installed, so it is marked [InstallsApp]
 * and left out of `connectedDebugAndroidTest`. `make test-install` runs it alone.
 */
@InstallsApp
class InstallCatalogTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test(timeout = 10 * 60 * 1000)
    fun installsClipboardEditorFromTheCatalog() {
        shell("pm uninstall $APP_ID")
        shell("appops set $PACKAGE REQUEST_INSTALL_PACKAGES allow")
        passOnboarding()
        composeRule.waitUntil(CATALOG_WAIT_MILLIS) {
            composeRule.onAllNodesWithTag("searchField").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("searchField").performClick()
        composeRule.onNodeWithTag("searchField").performTextInput(APP_NAME)
        composeRule.onNodeWithTag("searchField").performImeAction()
        composeRule.waitUntil(30_000) {
            composeRule.onAllNodesWithTag("searchResult:$APP_ID").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("searchResult:$APP_ID").performClick()
        composeRule.waitUntil(20_000) {
            composeRule.onAllNodesWithTag("appDetail").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitUntil(20_000) {
            composeRule.onAllNodesWithTag("installApp").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("installApp").performClick()
        composeRule.waitUntil(20_000) {
            composeRule.onAllNodesWithTag("installConfirm").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("installConfirm").performClick()

        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val deadline = System.nanoTime() + 3L * 60 * 1_000_000_000
        var installed = false
        while (System.nanoTime() < deadline) {
            if (device.currentPackageName != PACKAGE) {
                installerButton(device)?.click()
                Thread.sleep(2_000)
                continue
            }
            if (visible("openApp")) {
                installed = true
                break
            }
            if (visible("confirmInstall")) composeRule.onNodeWithTag("confirmInstall").performClick()
            Thread.sleep(2_000)
        }
        assertTrue("install did not finish", installed)

        val path = shell("pm path $APP_ID")
        assertTrue(path, path.contains("package:"))
        val installer = shell("pm list packages -i $APP_ID")
        assertTrue(installer, installer.contains("installer=$PACKAGE"))

        composeRule.onNodeWithTag("tabMyApps").performClick()
        composeRule.waitUntil(20_000) { visible("installed:$APP_ID") }
    }

    /** A button of the package installer only, so a screen of another app that says "Install" is not tapped. */
    private fun installerButton(device: UiDevice): UiObject2? =
        INSTALLER_PACKAGES.firstNotNullOfOrNull { installer ->
            INSTALLER_BUTTONS.firstNotNullOfOrNull { label -> device.findObject(By.pkg(installer).text(label)) }
        }

    private fun visible(tag: String): Boolean = runCatching {
        composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }.getOrDefault(false)

    private fun passOnboarding() {
        if (composeRule.onAllNodesWithTag("onboardingDirect").fetchSemanticsNodes().isNotEmpty()) {
            composeRule.onNodeWithTag("onboardingDirect").performClick()
            composeRule.waitForIdle()
        }
        if (composeRule.onAllNodesWithTag("onboardingPrimary").fetchSemanticsNodes().isNotEmpty()) {
            composeRule.onNodeWithTag("onboardingPrimary").performClick()
            composeRule.waitForIdle()
        }
        if (composeRule.onAllNodesWithTag("onboardingSkip").fetchSemanticsNodes().isNotEmpty()) {
            composeRule.onNodeWithTag("onboardingSkip").performClick()
        }
    }

    private fun shell(command: String): String {
        val pipe = InstrumentationRegistry.getInstrumentation()
            .uiAutomation
            .executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(pipe).bufferedReader().use { it.readText() }
    }

    private companion object {
        const val PACKAGE = "dev.zapstore.app"
        const val APP_ID = "com.trianguloy.clipboardeditor"
        const val APP_NAME = "Simple Clipboard Editor"
        const val CATALOG_WAIT_MILLIS = 5 * 60 * 1000L
        val INSTALLER_PACKAGES = listOf("com.google.android.packageinstaller", "com.android.packageinstaller")
        val INSTALLER_BUTTONS = listOf("Install", "Update", "Done")
    }
}
