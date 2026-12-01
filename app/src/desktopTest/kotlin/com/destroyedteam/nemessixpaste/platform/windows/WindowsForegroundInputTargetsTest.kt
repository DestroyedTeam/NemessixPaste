package com.destroyedteam.nemessixpaste.platform.windows

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class WindowsForegroundInputTargetsTest {
    private val frame = WindowsInputWindowIdentity(window = 200L, threadId = 20, processId = 200)
    private val child = WindowsInputWindowIdentity(window = 400L, threadId = 40, processId = 400)
    private val observed =
        WindowsForegroundFocusObservation(
            foreground = frame,
            activeWindow = frame.window,
            focus = child,
            focusRoot = frame.window,
            focusRootOwner = frame.window,
            hasMenu = false,
        )

    @Test
    fun `UWP hosted focus child is attached before the existing frame and native AWT owners`() {
        assertEquals(listOf(40, 20, 30), route())
    }

    @Test
    fun `focused child routing depends on live relationships not process names or window classes`() {
        val sameProcessChild = observed.copy(focus = child.copy(processId = frame.processId))
        assertEquals(listOf(40, 20, 30), route(before = sameProcessChild))
    }

    @Test
    fun `ordinary Win32 control sharing the foreground thread keeps exactly the prior route`() {
        assertEquals(listOf(20, 30), route(before = observed.copy(focus = child.copy(threadId = 20))))
        assertEquals(listOf(20, 30), route(before = observed.copy(focus = frame)))
        assertEquals(listOf(20, 30), route(before = null))
    }

    @Test
    fun `null zero or invalid focus identities never add a queue`() {
        for (focus in listOf(null, child.copy(window = 0), child.copy(threadId = 0), child.copy(processId = 0))) {
            assertEquals(listOf(20, 30), route(before = observed.copy(focus = focus)))
        }
    }

    @Test
    fun `invalid foreground identity never authorizes a focused child`() {
        for (foreground in listOf(frame.copy(window = 0), frame.copy(threadId = 0), frame.copy(processId = 0))) {
            assertNull(windowsFocusedChildThreadCandidate(10, 100, 30, observed.copy(foreground = foreground)))
        }
    }

    @Test
    fun `both parent root and root owner must be the actual foreground`() {
        for (observation in listOf(
            observed.copy(focusRoot = 500L),
            observed.copy(focusRoot = 0),
            observed.copy(focusRootOwner = 500L),
            observed.copy(focusRootOwner = 0),
        )) {
            assertEquals(listOf(20, 30), route(before = observation))
        }
    }

    @Test
    fun `the GUI active window must match the sampled foreground and have no menu`() {
        assertEquals(listOf(20, 30), route(before = observed.copy(activeWindow = 500L)))
        assertEquals(listOf(20, 30), route(before = observed.copy(activeWindow = 0)))
        assertEquals(listOf(20, 30), route(before = observed.copy(hasMenu = true)))
    }

    @Test
    fun `the foreground handle cannot masquerade as a child owned by a different thread`() {
        assertEquals(listOf(20, 30), route(before = observed.copy(focus = child.copy(window = frame.window))))
    }

    @Test
    fun `no new edge targets the caller native target or existing foreground thread`() {
        for (threadId in listOf(10, 20, 30)) {
            assertEquals(listOf(20, 30), route(before = observed.copy(focus = child.copy(threadId = threadId))))
        }
    }

    @Test
    fun `self owned foreground and self owned focus windows never grant an extra input route`() {
        assertEquals(listOf(20, 30), route(before = observed.copy(focus = child.copy(processId = 100))))
        assertEquals(listOf(20, 30), route(before = observed.copy(foreground = frame.copy(processId = 100))))
    }

    @Test
    fun `failed second GUI query preserves the legacy route`() {
        assertEquals(listOf(20, 30), route(after = null, currentForeground = frame))
    }

    @Test
    fun `changed or destroyed focus between the two observations rejects the extra queue`() {
        val changes =
            listOf(
                observed.copy(focus = null),
                observed.copy(focus = child.copy(window = 401L)),
                observed.copy(focus = child.copy(threadId = 41)),
                observed.copy(focus = child.copy(processId = 401)),
                observed.copy(focusRoot = 500L),
                observed.copy(focusRootOwner = 500L),
                observed.copy(activeWindow = 500L),
                observed.copy(hasMenu = true),
            )
        for (changed in changes) {
            assertEquals(listOf(20, 30), route(after = changed), changed.toString())
        }
    }

    @Test
    fun `foreground identity changing between observations rejects stale focus even at the same handle`() {
        for (changed in listOf(frame.copy(window = 201L), frame.copy(threadId = 21), frame.copy(processId = 201))) {
            assertEquals(
                listOf(changed.threadId, 30),
                route(after = observed.copy(foreground = changed), currentForeground = changed),
            )
        }
    }

    @Test
    fun `foreground change after both stable observations still rejects the stale child`() {
        for (current in listOf(frame.copy(window = 201L), frame.copy(threadId = 21), frame.copy(processId = 201))) {
            assertEquals(listOf(current.threadId, 30), route(currentForeground = current))
        }
        assertEquals(listOf(20, 30), route(currentForeground = null))
    }

    @Test
    fun `legacy frame thread must belong to the final foreground identity`() {
        assertEquals(listOf(21, 30), route(foregroundThreadId = 21))
    }

    @Test
    fun `zero caller never attaches and invalid caller process does not add a focused child`() {
        assertEquals(emptyList(), route(callerThreadId = 0))
        assertEquals(listOf(20, 30), route(callerProcessId = 0))
    }

    @Test
    fun `legacy route deduplicates owners and excludes the caller and zero thread IDs`() {
        assertEquals(listOf(20), route(before = null, targetThreadId = 20))
        assertEquals(listOf(20), route(before = null, targetThreadId = 10))
        assertEquals(listOf(30), route(before = null, foregroundThreadId = 10))
        assertEquals(listOf(30), route(before = null, foregroundThreadId = 0))
        assertEquals(listOf(20), route(before = null, targetThreadId = 0))
    }

    @Test
    fun `all three successful attachments release in reverse order after one activation`() {
        val calls = mutableListOf<Triple<Int, Int, Boolean>>()
        var activations = 0
        assertTrue(
            withWindowsInputAttachment(10, route(), { from, to, attach ->
                calls.add(Triple(from, to, attach))
                true
            }) {
                activations++
                true
            },
        )
        assertEquals(1, activations)
        assertEquals(
            listOf(
                Triple(10, 40, true),
                Triple(10, 20, true),
                Triple(10, 30, true),
                Triple(10, 30, false),
                Triple(10, 20, false),
                Triple(10, 40, false),
            ),
            calls,
        )
    }

    @Test
    fun `failed child attachment still executes both legacy edges and ordinary activation once`() {
        val calls = mutableListOf<Pair<Int, Boolean>>()
        var activations = 0
        assertTrue(
            withWindowsInputAttachment(10, route(), { _, to, attach ->
                calls.add(to to attach)
                to != 40
            }) {
                activations++
                true
            },
        )
        assertEquals(1, activations)
        assertEquals(listOf(40 to true, 20 to true, 30 to true, 30 to false, 20 to false), calls)
    }

    @Test
    fun `denied frame attachment does not discard the validated focus child`() {
        val calls = mutableListOf<Pair<Int, Boolean>>()
        assertTrue(
            withWindowsInputAttachment(10, route(), { _, to, attach ->
                calls.add(to to attach)
                to != 20
            }) { true },
        )
        assertEquals(listOf(40 to true, 20 to true, 30 to true, 30 to false, 40 to false), calls)
    }

    @Test
    fun `activation failure releases every successfully attached queue without retrying`() {
        val calls = mutableListOf<Pair<Int, Boolean>>()
        assertFailsWith<IllegalStateException> {
            withWindowsInputAttachment(10, route(), { _, to, attach ->
                calls.add(to to attach)
                true
            }) { error("activation failed") }
        }
        assertEquals(listOf(40 to true, 20 to true, 30 to true, 30 to false, 20 to false, 40 to false), calls)
    }

    @Test
    fun `a denied detach does not skip the remaining reverse detach attempts`() {
        val calls = mutableListOf<Pair<Int, Boolean>>()
        withWindowsInputAttachment(10, route(), { _, to, attach ->
            calls.add(to to attach)
            attach || to != 30
        }) { true }
        assertEquals(listOf(40 to true, 20 to true, 30 to true, 30 to false, 20 to false, 40 to false), calls)
    }

    @Test
    fun `throwing detaches still attempt every edge and surface the first cleanup error`() {
        val calls = mutableListOf<Pair<Int, Boolean>>()
        val first = IllegalStateException("target detach failed")
        val second = IllegalArgumentException("frame detach failed")
        val thrown =
            assertFailsWith<IllegalStateException> {
                withWindowsInputAttachment(10, route(), { _, to, attach ->
                    calls.add(to to attach)
                    if (!attach && to == 30) throw first
                    if (!attach && to == 20) throw second
                    true
                }) { true }
            }
        assertSame(first, thrown)
        assertEquals(listOf(second), thrown.suppressed.toList())
        assertEquals(listOf(40 to true, 20 to true, 30 to true, 30 to false, 20 to false, 40 to false), calls)
    }

    @Test
    fun `action error remains primary while all detach exceptions are suppressed in cleanup order`() {
        val calls = mutableListOf<Pair<Int, Boolean>>()
        val actionFailure = IllegalStateException("activation failed")
        val firstCleanupFailure = IllegalArgumentException("target detach failed")
        val secondCleanupFailure = UnsupportedOperationException("frame detach failed")
        val thrown =
            assertFailsWith<IllegalStateException> {
                withWindowsInputAttachment(10, route(), { _, to, attach ->
                    calls.add(to to attach)
                    if (!attach && to == 30) throw firstCleanupFailure
                    if (!attach && to == 20) throw secondCleanupFailure
                    true
                }) { throw actionFailure }
            }
        assertSame(actionFailure, thrown)
        assertEquals(listOf(firstCleanupFailure, secondCleanupFailure), thrown.suppressed.toList())
        assertEquals(listOf(40 to true, 20 to true, 30 to true, 30 to false, 20 to false, 40 to false), calls)
    }

    @Test
    fun `throwing attach cleans earlier successful edges without invoking the action or obscuring the error`() {
        val calls = mutableListOf<Pair<Int, Boolean>>()
        val attachFailure = IllegalStateException("target attach failed")
        val cleanupFailure = IllegalArgumentException("frame detach failed")
        var activations = 0
        val thrown =
            assertFailsWith<IllegalStateException> {
                withWindowsInputAttachment(10, route(), { _, to, attach ->
                    calls.add(to to attach)
                    if (attach && to == 30) throw attachFailure
                    if (!attach && to == 20) throw cleanupFailure
                    true
                }) { activations++ }
            }
        assertSame(attachFailure, thrown)
        assertEquals(listOf(cleanupFailure), thrown.suppressed.toList())
        assertEquals(listOf(40 to true, 20 to true, 30 to true, 20 to false, 40 to false), calls)
        assertEquals(0, activations)
    }

    @Test
    fun `throwing first attach has no successful edge to detach and preserves the original exception`() {
        val calls = mutableListOf<Pair<Int, Boolean>>()
        val attachFailure = IllegalStateException("first attach failed")
        var activations = 0
        val thrown =
            assertFailsWith<IllegalStateException> {
                withWindowsInputAttachment(10, route(), { _, to, attach ->
                    calls.add(to to attach)
                    throw attachFailure
                }) { activations++ }
            }
        assertSame(attachFailure, thrown)
        assertTrue(thrown.suppressed.isEmpty())
        assertEquals(listOf(40 to true), calls)
        assertEquals(0, activations)
    }

    @Test
    fun `a callback rethrowing the primary exception cannot interrupt cleanup through self suppression`() {
        val calls = mutableListOf<Pair<Int, Boolean>>()
        val sameFailure = IllegalStateException("shared failure instance")
        val thrown =
            assertFailsWith<IllegalStateException> {
                withWindowsInputAttachment(10, route(), { _, to, attach ->
                    calls.add(to to attach)
                    if (!attach) throw sameFailure
                    true
                }) { throw sameFailure }
            }
        assertSame(sameFailure, thrown)
        assertTrue(thrown.suppressed.isEmpty())
        assertEquals(listOf(40 to true, 20 to true, 30 to true, 30 to false, 20 to false, 40 to false), calls)
    }

    @Test
    fun `repeated identical cleanup exception is visible without self suppression or skipping an edge`() {
        val calls = mutableListOf<Pair<Int, Boolean>>()
        val sameFailure = IllegalStateException("shared detach failure instance")
        val thrown =
            assertFailsWith<IllegalStateException> {
                withWindowsInputAttachment(10, route(), { _, to, attach ->
                    calls.add(to to attach)
                    if (!attach) throw sameFailure
                    true
                }) { true }
            }
        assertSame(sameFailure, thrown)
        assertTrue(thrown.suppressed.isEmpty())
        assertEquals(listOf(40 to true, 20 to true, 30 to true, 30 to false, 20 to false, 40 to false), calls)
    }

    private fun route(
        before: WindowsForegroundFocusObservation? = observed,
        after: WindowsForegroundFocusObservation? = before,
        currentForeground: WindowsInputWindowIdentity? = after?.foreground,
        foregroundThreadId: Int = currentForeground?.threadId ?: 20,
        callerThreadId: Int = 10,
        callerProcessId: Int = 100,
        targetThreadId: Int = 30,
    ): List<Int> =
        windowsForegroundInputTargets(
            callerThreadId = callerThreadId,
            callerProcessId = callerProcessId,
            targetThreadId = targetThreadId,
            foregroundThreadId = foregroundThreadId,
            before = before,
            after = after,
            currentForeground = currentForeground,
        )
}
