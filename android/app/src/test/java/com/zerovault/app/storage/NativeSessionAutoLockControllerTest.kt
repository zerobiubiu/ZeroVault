package com.zerovault.app.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeSessionAutoLockControllerTest {
  private class FakeScheduler {
    val tasks = mutableListOf<Pair<Long, () -> Unit>>()
    var cancelCalls = 0

    fun schedule(delayMs: Long, action: () -> Unit): () -> Unit {
      tasks.add(delayMs to action)
      return { cancelCalls += 1 }
    }
  }

  @Test
  fun timeoutZeroLocksImmediatelyAndNegativeNeverLocks() {
    var locks = 0
    val scheduler = FakeScheduler()
    val controller = NativeSessionAutoLockController({ locks += 1 }, scheduler::schedule)

    controller.onAppBackgrounded(0L)
    assertEquals(1, locks)
    assertFalse(controller.hasPendingLock())

    controller.onAppBackgrounded(-1L)
    assertEquals(1, locks)
    assertFalse(controller.hasPendingLock())
    assertTrue(scheduler.tasks.isEmpty())
  }

  @Test
  fun pendingLockFiresAndForegroundCancelsStaleCallback() {
    var locks = 0
    val scheduler = FakeScheduler()
    val controller = NativeSessionAutoLockController({ locks += 1 }, scheduler::schedule)

    controller.onAppBackgrounded(5_000L)
    assertTrue(controller.hasPendingLock())
    assertEquals(5_000L, scheduler.tasks.single().first)
    scheduler.tasks.single().second()
    assertEquals(1, locks)
    assertFalse(controller.hasPendingLock())

    controller.onAppBackgrounded(5_000L)
    controller.onAppForegrounded()
    assertFalse(controller.hasPendingLock())
    assertEquals(1, scheduler.cancelCalls)
    // 即使旧回调被错误触发，generation 也保证不锁库
    scheduler.tasks.last().second()
    assertEquals(1, locks)
  }
}
