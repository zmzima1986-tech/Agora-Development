// SPDX-License-Identifier: GPL-3.0-only
package com.newoether.agora.ui.workspacepanel

import org.junit.Test

class WorkspacePresentationTest {
    private val owner = WorkspaceOwner("conversation-a", "project-a")
    private val snapshot = WorkspaceSnapshot(owner, "Project A")

    @Test
    fun matchingOwnerReceivesSameSnapshot() {
        check(snapshot.forOwner(owner) === snapshot)
    }

    @Test
    fun staleOwnerNeverExposesSnapshot() {
        check(snapshot.forOwner(WorkspaceOwner("conversation-b", "project-a")) == null)
        check(snapshot.forOwner(WorkspaceOwner("conversation-a", "project-b")) == null)
        check(snapshot.forOwner(null) == null)
        check((null as WorkspaceSnapshot?).forOwner(owner) == null)
    }

    @Test
    fun disconnectedPanelsDoNotPretendToHaveData() {
        check(snapshot.terminal === WorkspaceRead.NotConnected)
        check(snapshot.git === WorkspaceRead.NotConnected)
        check(snapshot.files === WorkspaceRead.NotConnected)
        check(snapshot.tasks === WorkspaceRead.NotConnected)
        check(snapshot.build === WorkspaceRead.NotConnected)
        check(WorkspaceActions().submitCommand == null)
        check(WorkspaceActions().stopRun == null)
    }

    @Test
    fun commandRequiresActualCapabilityAndCallback() {
        val blocked = WorkspaceTerminal(emptyList())
        val available = blocked.copy(acceptsCommands = true)
        check(!canSubmitWorkspaceCommand("git status", blocked, true))
        check(!canSubmitWorkspaceCommand("git status", available, false))
        check(!canSubmitWorkspaceCommand(" \t\n", available, true))
        check(!canSubmitWorkspaceCommand("a".repeat(8193), available, true))
        check(canSubmitWorkspaceCommand("git status", available, true))
        check(canSubmitWorkspaceCommand("a".repeat(8192), available, true))
    }

    @Test
    fun outputWindowPreservesOrderAndTypes() {
        val a = WorkspaceOutput(WorkspaceOutputKind.COMMAND, "git status")
        val b = WorkspaceOutput(WorkspaceOutputKind.STDOUT, "On branch dev")
        val c = WorkspaceOutput(WorkspaceOutputKind.STDERR, "error")
        val full = listOf(a, b, c)
        val view = workspaceOutputWindow(full, maxEntries = 2)
        check(view.entries == listOf(b, c))
        check(view.omittedEntries == 1 && view.isTruncated)
        check(full == listOf(a, b, c))
    }

    @Test
    fun outputCharacterBudgetIsBounded() {
        val items = listOf(
            WorkspaceOutput(WorkspaceOutputKind.INFO, "0123456789"),
            WorkspaceOutput(WorkspaceOutputKind.STDOUT, "abcdefghij"),
        )
        val view = workspaceOutputWindow(items, maxCharacters = 7, maxEntryCharacters = 5)
        check(view.entries.map { it.text } == listOf("89", "fghij"))
        check(view.entries.sumOf { it.text.length } == 7)
        check(view.omittedEntries == 0 && view.omittedCharacters == 13L)
    }

    @Test
    fun clippingDoesNotCreateBrokenSurrogatePair() {
        val output = listOf(WorkspaceOutput(WorkspaceOutputKind.STDOUT, "ab\uD83D\uDE00z"))
        val view = workspaceOutputWindow(output, maxCharacters = 2)
        check(view.entries.single().text == "z")
        check(view.isTruncated)
        val enough = workspaceOutputWindow(output, maxCharacters = 3)
        check(enough.entries.single().text == "\uD83D\uDE00z")
    }

    @Test
    fun emptyAndUntruncatedLogsAreDistinguished() {
        val empty = workspaceOutputWindow(emptyList())
        check(empty.entries.isEmpty() && !empty.isTruncated)
        val original = listOf(WorkspaceOutput(WorkspaceOutputKind.STDOUT, "ok"))
        val full = workspaceOutputWindow(original)
        check(full.entries == original && !full.isTruncated)
    }

    @Test
    fun largeOutputCannotExceedDisplayBudget() {
        val input = List(2000) { i -> WorkspaceOutput(WorkspaceOutputKind.STDOUT, "$i:" + "x".repeat(500)) }
        val view = workspaceOutputWindow(input)
        check(view.entries.size <= 400)
        check(view.entries.sumOf { it.text.length } <= 96_000)
        check(view.entries.last() == input.last())
        check(view.isTruncated)
    }
}
