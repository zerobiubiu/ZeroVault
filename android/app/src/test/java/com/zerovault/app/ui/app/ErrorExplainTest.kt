package com.zerovault.app.ui.app

import com.zerovault.app.network.WebDavTransportException
import com.zerovault.app.storage.SafBackupException
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class ErrorExplainTest {
  @Test
  fun webDavTransportErrorKeepsSpecificMessage() {
    val message = "认证失败或权限不足，请检查账号与应用专用密码（HTTP 401）"
    assertEquals(message, WebDavTransportException("AUTH_FAILED", message).explain())
  }

  @Test
  fun safBackupErrorKeepsSpecificMessage() {
    assertEquals("外部文件写入前备份失败", SafBackupException("外部文件写入前备份失败").explain())
  }

  @Test
  fun tlsAndNetworkErrorsAreNotMappedToFileIo() {
    assertEquals("无法验证服务器证书，请检查地址和系统信任设置。", SSLHandshakeException("x").explain())
    assertEquals("无法解析服务器地址，请检查网络和域名。", UnknownHostException("x").explain())
    assertEquals("无法连接服务器，请检查网络、端口与地址。", ConnectException("x").explain())
    assertEquals("连接服务器超时，请检查网络后重试。", SocketTimeoutException("x").explain())
  }
}
