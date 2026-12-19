package com.zerovault.app.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardGuardAndScreenOffTest {
  private class FakeClipboardPort : ClipboardPort {
    val listeners = mutableListOf<() -> Unit>()
    val history = mutableListOf<String>()
    var clearCount = 0
    var syncNotify = true

    override fun setSensitive(text: String, label: String) {
      history.add("set:$label")
      if (syncNotify) listeners.toList().forEach { it() }
    }

    override fun clear() {
      clearCount += 1
      history.add("clear")
    }

    override fun addListener(listener: () -> Unit) {
      listeners.add(listener)
    }

    override fun removeListener(listener: () -> Unit) {
      listeners.remove(listener)
    }

    fun externalCopy() {
      history.add("external")
      listeners.toList().forEach { it() }
    }
  }

  private class FakeScheduler : ClearScheduler {
    val tasks = mutableListOf<Pair<Long, () -> Unit>>()
    var cancelled = 0

    override fun schedule(delayMs: Long, action: () -> Unit): () -> Unit {
      val holder = arrayOfNulls<() -> Unit>(1)
      val task: () -> Unit = {
        if (holder[0] != null) action()
      }
      tasks.add(delayMs to task)
      holder[0] = action
      return {
        holder[0] = null
        cancelled += 1
      }
    }

    fun runLast() {
      val task = tasks.last().second
      task()
    }
  }

  @Test
  fun clearsWhenNoExternalCopyHappened_evenWithSynchronousSelfNotification() {
    val port = FakeClipboardPort()
    val scheduler = FakeScheduler()
    val guard = ClipboardGuard(port, scheduler)
    assertTrue(guard.copySensitive("secret", "label", 30_000))
    // synchronous self event 已把 generation 从 0 增到 1
    scheduler.runLast()
    assertEquals(1, port.clearCount)

    // 异步自身事件场景
    port.syncNotify = false
    assertTrue(guard.copySensitive("secret2", "label", 30_000))
    port.listeners.toList().forEach { it() } // 延迟到达的自身事件，gen +1
    scheduler.runLast()
    assertEquals(2, port.clearCount)
  }

  @Test
  fun externalCopyAfterSensitiveCopyPreventsStaleClear() {
    val port = FakeClipboardPort()
    val scheduler = FakeScheduler()
    val guard = ClipboardGuard(port, scheduler)
    guard.copySensitive("secret", "label", 30_000)
    port.externalCopy()
    scheduler.runLast()
    assertEquals(0, port.clearCount)
    assertTrue(port.history.contains("external"))
  }

  @Test
  fun newSensitiveCopyCancelsPreviousScheduledClear() {
    val port = FakeClipboardPort()
    val scheduler = FakeScheduler()
    val guard = ClipboardGuard(port, scheduler)
    guard.copySensitive("one", "a", 30_000)
    val oldTask = scheduler.tasks.last().second
    guard.copySensitive("two", "b", 30_000)
    assertTrue(scheduler.cancelled >= 1)
    // 旧任务已被取消（holder 置空），执行它不会清空当前剪贴板
    oldTask()
    assertEquals(0, port.clearCount)
    guard.destroy()
  }

  @Test
  fun screenOffLocksImmediatelyOnlyWhenSessionActiveAndEventHasNoStaleResidue() {
    var locked = 0
    var clearedAutofill = 0
    var active = false
    val controller = ScreenOffLockController(
      lockNativeSession = { locked += 1 },
      clearAutofillSession = { clearedAutofill += 1 },
      hasActiveSession = { active },
    )
    controller.configure(true)
    // 无活跃会话：仍执行原生锁库/清理，但不留下 legacy 标志
    assertTrue(controller.onScreenOff())
    assertEquals(1, locked)
    assertEquals(1, clearedAutofill)
    assertFalse(controller.consumeLegacyLockEvent())

    active = true
    assertTrue(controller.onScreenOff())
    assertTrue(controller.consumeLegacyLockEvent())
    assertFalse(controller.consumeLegacyLockEvent())

    // 解锁时必须清理残留；禁用后熄屏不执行锁库
    active = true
    controller.onScreenOff()
    controller.onSessionUnlocked()
    assertFalse(controller.consumeLegacyLockEvent())
    controller.configure(false)
    val before = locked
    assertFalse(controller.onScreenOff())
    assertEquals(before, locked)
  }
}
