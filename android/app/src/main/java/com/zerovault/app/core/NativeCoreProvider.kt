package com.zerovault.app.core

import android.content.Context
import java.io.File

/** Android 进程内单例仓库提供者；测试直接构造 VaultSessionRepository 临时目录即可。 */
object NativeCoreProvider {
  @Volatile
  private var repository: VaultSessionRepository? = null

  fun repository(context: Context): VaultSessionRepository {
    val existing = repository
    if (existing != null) return existing
    synchronized(this) {
      val again = repository
      if (again != null) return again
      val root = File(context.applicationContext.filesDir, "zerovault")
      val created = VaultSessionRepository(root)
      repository = created
      return created
    }
  }

  /** 仅测试/进程隔离使用：替换或清除当前仓库。 */
  fun resetForTests(replacement: VaultSessionRepository? = null) {
    synchronized(this) {
      repository = replacement
    }
  }
}
