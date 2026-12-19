package com.zerovault.app.storage

import androidx.annotation.RequiresApi
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/**
 * 仅在 Android API 26+（或 JVM 单测）加载的 NIO 文件操作封装。
 * 与 [PrivateFileStore] 分离，避免 minSdk 24/25 设备在类加载时解析 java.nio.file。
 */
@RequiresApi(26)
internal object NioFileOps {
  fun moveAtomic(tmp: File, target: File) {
    try {
      Files.move(
        tmp.toPath(),
        target.toPath(),
        StandardCopyOption.ATOMIC_MOVE,
        StandardCopyOption.REPLACE_EXISTING,
      )
    } catch (_: Exception) {
      Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
  }

  fun syncDirectory(dir: File) {
    FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) }
  }
}
