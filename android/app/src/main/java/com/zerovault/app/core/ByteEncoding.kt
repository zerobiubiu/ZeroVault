package com.zerovault.app.core

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/** 严格 UTF-8 / Base64 / Hex 工具：避免 android.util.Base64 在 JVM 单测中触发 Stub。 */
object ByteEncoding {
  @OptIn(ExperimentalEncodingApi::class)
  fun base64Encode(bytes: ByteArray): String = Base64.Default.encode(bytes)

  @OptIn(ExperimentalEncodingApi::class)
  fun base64Decode(text: String): ByteArray = Base64.Default.decode(text)

  fun decodeUtf8Strict(bytes: ByteArray): String {
    val decoder = StandardCharsets.UTF_8.newDecoder()
      .onMalformedInput(CodingErrorAction.REPORT)
      .onUnmappableCharacter(CodingErrorAction.REPORT)
    return decoder.decode(ByteBuffer.wrap(bytes)).toString()
  }

  fun toHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

  fun isSha256Hex(value: String): Boolean = value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }
}
