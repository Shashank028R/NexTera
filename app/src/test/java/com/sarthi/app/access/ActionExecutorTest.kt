package com.sarthi.app.access

import com.sarthi.app.safety.ActionResult
import com.sarthi.app.safety.AgentAction
import com.sarthi.app.safety.InMemoryBlockedPackagesStore
import com.sarthi.app.safety.KillSwitchController
import com.sarthi.app.safety.NodeTargetInfo
import com.sarthi.app.safety.SafetyGate
import com.sarthi.app.safety.ScrollDirection
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeActionBackend : ActionBackend {
    var fgPackage: String = "com.android.vending"
    var targets: MutableMap<Int, NodeTargetInfo> = mutableMapOf()
    var tapCalled = false
    var typeCalled = false
    var enterCalled = false
    var scrollCalled = false

    override fun currentForegroundPackage(): String = fgPackage
    override fun appLabelForPackage(packageName: String): String = packageName
    override fun currentScreenSummaryText(): String = ""
    override fun readScreenJson(): String = """{"package":"$fgPackage","nodes":[]}"""
    override fun lookupFreshTarget(id: Int): TargetLookupResult =
        targets[id]?.let { TargetLookupResult.Found(it) }
            ?: TargetLookupResult.Missing("Target id $id missing")

    override fun resolveLauncherApp(name: String): ResolvedAppInfo? =
        if (name.equals("Play Store", ignoreCase = true)) {
            ResolvedAppInfo("com.android.vending", "Play Store")
        } else {
            null
        }

    override suspend fun performTap(id: Int): ActionResult {
        tapCalled = true
        return ActionResult.Success("Tapped #$id")
    }

    override suspend fun performLongPress(id: Int): ActionResult = ActionResult.Success("Long-pressed #$id")

    override suspend fun performTypeText(id: Int, text: String): ActionResult {
        typeCalled = true
        return ActionResult.Success("Typed into #$id")
    }

    override suspend fun performPressEnter(): ActionResult {
        enterCalled = true
        return ActionResult.Success("Pressed Enter")
    }

    override suspend fun performScroll(id: Int, direction: ScrollDirection): ActionResult {
        scrollCalled = true
        return ActionResult.Success("Scrolled #$id")
    }

    override suspend fun performSwipe(x1: Int, y1: Int, x2: Int, y2: Int): ActionResult = ActionResult.Success("Swiped")
    override fun performGlobalBack(): Boolean = true
    override fun performGlobalHome(): Boolean = true
    override fun performGlobalRecents(): Boolean = true
    override fun performGlobalNotifications(): Boolean = true
    override fun launchApp(packageName: String, label: String): ActionResult = ActionResult.Success("Launched $label")
    override fun launchSettings(page: String): ActionResult = ActionResult.Success("Opened $page")
}

class ActionExecutorTest {

    @Test
    fun missingTargetReturnsErrorWithoutActing() = runTest {
        val backend = FakeActionBackend()
        val executor = ActionExecutor(
            backend = backend,
            safetyGate = SafetyGate(InMemoryBlockedPackagesStore()),
            killSwitch = KillSwitchController(),
            confirmationHandler = { true },
        )

        val result = executor.execute(AgentAction.Tap(99))
        assertTrue(result is ActionResult.Error)
        assertFalse(backend.tapCalled)
    }

    @Test
    fun blockedPasswordTypingNeverCallsBackend() = runTest {
        val backend = FakeActionBackend()
        backend.targets[1] = NodeTargetInfo(
            id = 1,
            packageName = "com.example.app",
            className = "EditText",
            text = null,
            contentDescription = "Password",
            isPassword = true,
            isEditable = true,
        )
        val executor = ActionExecutor(
            backend = backend,
            safetyGate = SafetyGate(InMemoryBlockedPackagesStore()),
            killSwitch = KillSwitchController(),
            confirmationHandler = { true },
        )

        val result = executor.execute(AgentAction.TypeText(1, "secret"))
        assertTrue(result is ActionResult.Blocked)
        assertFalse(backend.typeCalled)
    }

    @Test
    fun deniedConfirmationDoesNotExecuteDelete() = runTest {
        val backend = FakeActionBackend()
        backend.targets[2] = NodeTargetInfo(
            id = 2,
            packageName = "com.coloros.filemanager",
            className = "Button",
            text = "Delete",
            contentDescription = null,
            isClickable = true,
        )
        var confirmPrompted = false
        val executor = ActionExecutor(
            backend = backend,
            safetyGate = SafetyGate(InMemoryBlockedPackagesStore()),
            killSwitch = KillSwitchController(),
            confirmationHandler = {
                confirmPrompted = true
                false
            },
        )

        val result = executor.execute(AgentAction.Tap(2))
        assertTrue(confirmPrompted)
        assertTrue(result is ActionResult.Denied)
        assertFalse(backend.tapCalled)
    }

    @Test
    fun confirmedActionRechecksTargetBeforeActing() = runTest {
        val backend = FakeActionBackend()
        backend.targets[2] = NodeTargetInfo(
            id = 2,
            packageName = "com.coloros.filemanager",
            className = "Button",
            text = "Delete",
            contentDescription = null,
            isClickable = true,
        )
        val executor = ActionExecutor(
            backend = backend,
            safetyGate = SafetyGate(InMemoryBlockedPackagesStore()),
            killSwitch = KillSwitchController(),
            confirmationHandler = {
                // Simulate screen changing while user read the confirmation card.
                backend.targets.remove(2)
                true
            },
        )

        val result = executor.execute(AgentAction.Tap(2))
        assertTrue(result is ActionResult.Error)
        assertFalse(backend.tapCalled)
    }

    @Test
    fun killSwitchCancelsWaitImmediately() = runTest {
        val backend = FakeActionBackend()
        val killSwitch = KillSwitchController()
        val executor = ActionExecutor(
            backend = backend,
            safetyGate = SafetyGate(InMemoryBlockedPackagesStore()),
            killSwitch = killSwitch,
            confirmationHandler = { true },
        )

        var result: ActionResult? = null
        val job = launch {
            killSwitch.registerJob(coroutineContext[kotlinx.coroutines.Job]!!)
            result = executor.execute(AgentAction.Wait(5_000L))
        }
        delay(50L)
        killSwitch.triggerStop()
        job.join()

        assertTrue(job.isCancelled)
        assertEquals(ActionResult.Cancelled("Stopped by kill switch."), result)
    }
}
