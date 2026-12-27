package com.opsdeck.app.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import com.opsdeck.app.ui.components.AlertDialog
import com.opsdeck.app.ui.components.LocalAppLocked
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** 1.0.0: a window that opens after the lock screen would lie above it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Final100LockedDialogTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun `a dialog waits for the unlock, and an open one stays`() {
        var isLocked by mutableStateOf(false)
        var isImportReady by mutableStateOf(false)
        rule.setContent {
            CompositionLocalProvider(LocalAppLocked provides isLocked) {
                AlertDialog(onDismissRequest = {}, confirmButton = {}, title = { Text("open before") })
                if (isImportReady) AlertDialog(onDismissRequest = {}, confirmButton = {}, title = { Text("What will change") })
            }
        }
        isLocked = true
        isImportReady = true
        rule.waitForIdle()
        rule.onAllNodesWithText("open before").assertCountEquals(1)
        rule.onAllNodesWithText("What will change").assertCountEquals(0)
        isLocked = false
        rule.waitForIdle()
        rule.onAllNodesWithText("What will change").assertCountEquals(1)
    }

    @Test
    fun `every dialog and sheet uses the variant that respects the lock`() {
        val ui = listOf(File("src/main/java/com/opsdeck/app/ui"), File("app/src/main/java/com/opsdeck/app/ui")).first { it.isDirectory }
        val direct = Regex("androidx\\.compose\\.(material3|ui\\.window)\\.(\\*|AlertDialog|BasicAlertDialog|Dialog|ModalBottomSheet)(?![A-Za-z])")
        // The lock screen itself is the exception
        val allowed = setOf("LockAwareDialogs.kt", "MainScreenChrome.kt")
        assertEquals(emptyList<String>(), ui.walk().filter { it.extension == "kt" && it.name !in allowed && direct.containsMatchIn(it.readText()) }.map { it.name }.toList())
    }
}
