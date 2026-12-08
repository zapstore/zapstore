package dev.zapstore.app

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import dev.zapstore.app.screens.CommentSheet
import dev.zapstore.app.screens.SocialUi
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Verifies the floating text selection toolbar (Cut / Copy / Paste / Select all) in [CommentSheet]
 * anchors next to the comment field instead of jumping to the top of the screen.
 */
class CommentSheetSelectionTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun selectionToolbarAnchorsNearCommentField() {
        var showSheet by mutableStateOf(false)
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                ZapstoreTheme {
                    Box(Modifier.fillMaxSize()) {
                        Button(onClick = { showSheet = true }, modifier = Modifier.testTag("openBtn")) { Text("Open") }
                        if (showSheet) {
                            CommentSheet(
                                title = "Add comment",
                                hint = "Write a comment…",
                                signInMessage = "Sign in",
                                postLabel = "Post comment",
                                social = SocialUi(signedIn = true),
                                onPost = {},
                                onSignIn = {},
                                onDismiss = { showSheet = false },
                            )
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("openBtn").performClick()
        composeRule.waitForIdle()
        Thread.sleep(600)

        val field = composeRule.onNodeWithTag("commentField")
        val lines = (1..12).joinToString("\n") { "Line $it sample comment text" }
        field.performTextInput(lines)
        composeRule.waitForIdle()
        Thread.sleep(300)

        field.performTouchInput { longClick(Offset(150f, 120f)) }
        composeRule.waitForIdle()
        Thread.sleep(400)

        val fieldBounds = field.fetchSemanticsNode().boundsInWindow
        val wordPopupY = findSelectionPopupY()
        assertNotNull("Expected selection popup to appear after long-pressing comment text", wordPopupY)
        assertTrue(
            "Selection popup ($wordPopupY) should stay near comment field (${fieldBounds.top}..${fieldBounds.bottom}), not at top of page",
            wordPopupY!!.toFloat() in (fieldBounds.top - 400f)..(fieldBounds.bottom + 400f),
        )

        clickSelectionPopupItem("Select all")
        composeRule.waitForIdle()
        Thread.sleep(400)

        val selectAllPopupY = findSelectionPopupY()
        assertNotNull("Expected selection popup to remain visible after Select all", selectAllPopupY)
        assertTrue(
            "Select-all popup ($selectAllPopupY) should stay near comment field (${fieldBounds.top}..${fieldBounds.bottom}), not at top of page",
            selectAllPopupY!!.toFloat() in (fieldBounds.top - 400f)..(fieldBounds.bottom + 400f),
        )
    }

    private fun findSelectionPopupY(): Int? {
        var result: Int? = null
        composeRule.runOnIdle {
            for (view in windowManagerViews()) {
                if (view.javaClass.name.contains("PopupDecorView") && containsText(view, "Copy")) {
                    val loc = IntArray(2)
                    view.getLocationOnScreen(loc)
                    result = loc[1]
                    break
                }
            }
        }
        return result
    }

    private fun clickSelectionPopupItem(label: String) {
        composeRule.runOnIdle {
            for (view in windowManagerViews()) {
                if (!view.javaClass.name.contains("PopupDecorView")) continue
                fun walk(node: View): Boolean {
                    if (node is TextView && node.text.toString() == label) {
                        var target: View? = node
                        while (target != null && !target.isClickable) target = target.parent as? View
                        target?.performClick()
                        return true
                    }
                    if (node is ViewGroup) {
                        for (i in 0 until node.childCount) if (walk(node.getChildAt(i))) return true
                    }
                    return false
                }
                if (walk(view)) break
            }
        }
    }

    private fun containsText(root: View, text: String): Boolean {
        if (root is TextView && root.text.toString() == text) return true
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) if (containsText(root.getChildAt(i), text)) return true
        }
        return false
    }

    @Suppress("UNCHECKED_CAST")
    private fun windowManagerViews(): List<View> {
        val wmgClass = Class.forName("android.view.WindowManagerGlobal")
        val wmg = wmgClass.getMethod("getInstance").invoke(null)
        val viewsField = wmgClass.getDeclaredField("mViews").apply { isAccessible = true }
        return viewsField.get(wmg) as List<View>
    }
}
