package com.opsdeck.app.ui.terminal

import androidx.compose.runtime.Composable
import com.opsdeck.app.ui.components.ConfirmActionDialog

/** The dialogs of the terminal page: another host, the startup command, and what ends a session. */
@Composable
internal fun TerminalQuestionDialogs(page: TerminalPage, onCloseTab: (String) -> Unit) {
    val questions = page.questions
    val session = page.session
    if (questions.isQuickConnectOpen) {
        FreeSshQuickConnectDialog(
            recentNodes = session.recentAdHocNodes.toList(),
            onDismiss = { questions.isQuickConnectOpen = false },
            onConnect = { target, password, pinBookmark ->
                questions.isQuickConnectOpen = false
                page.openAdHoc(target, password, pinBookmark)
            },
            onRemoveRecent = { adHoc -> page.askOrRemoveAdHoc(adHoc) },
            onClearRecent = { page.clearAdHocHosts() }
        )
    }

    questions.hostSwitch?.let { target ->
        ConfirmActionDialog(
            title = "Switch to ${target.hostname}?",
            message = "This ends the session on ${session.connectedHostname ?: page.selectedNode.hostname} in this tab and clears its screen. " +
                "Use + Tab to keep both open.",
            confirmLabel = "Switch",
            onConfirm = { page.switchTo(target) },
            onDismiss = { questions.hostSwitch = null }
        )
    }

    questions.adHocRemoval?.let { adHoc ->
        ConfirmActionDialog(
            title = "Remove ${adHoc.sshUser}@${adHoc.hostname}?",
            message = "You are connected to this host. The session ends and its output is lost.",
            confirmLabel = "Remove",
            onConfirm = { page.removeAdHoc(adHoc) },
            onDismiss = { questions.adHocRemoval = null }
        )
    }

    questions.tabClose?.let { tab ->
        ConfirmActionDialog(
            title = "Close terminal tab?",
            message = "The SSH session on ${tab.connectedHostname ?: "this tab"} ends and its output is lost.",
            confirmLabel = "Close tab",
            onConfirm = { onCloseTab(tab.sessionId) },
            onDismiss = { questions.tabClose = null }
        )
    }

    if (questions.isStartupCommandOpen) {
        TerminalStartupCommandDialog(
            hostname = page.selectedNode.hostname,
            initialCommand = page.startupCommand.orEmpty(),
            onDismiss = { questions.isStartupCommandOpen = false },
            onSave = { command ->
                page.saveStartupCommand(command)
                questions.isStartupCommandOpen = false
            }
        )
    }
}
