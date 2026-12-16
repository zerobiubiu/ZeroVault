package com.zerovault.app.autofill

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Android 原生自动填充 TOTP 验证码计算（进程内纯内存，不落盘、不写日志）：
 * 支持标准 otpauth://totp URI 的 Base32 密钥、SHA1/SHA256/SHA512、自定义位数与周期，
 * 以及 Steam Guard 5 位字母数字验证码（otpauth://steam 或 encoder=steam）。
 */
object AutofillTotp {
  private const val STEAM_CHARS = "23456789BCDFGHJKMNPQRTVWXY"

  fun computeCodeFromUri(uri: String, nowMs: Long = System.currentTimeMillis()): String? {
    return try {
      val trimmed = uri.trim()
      if (!trimmed.startsWith("otpauth://", ignoreCase = true)) return null
      val queryIndex = trimmed.indexOf('?')
      if (queryIndex < 0) return null
      val query = trimmed.substring(queryIndex + 1)
      val params = HashMap<String, String>()
      for (pair in query.split('&')) {
        val idx = pair.indexOf('=')
        if (idx <= 0) continue
        val key = URLDecoder.decode(pair.substring(0, idx), "UTF-8").lowercase()
        val value = URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
        params[key] = value
      }
      val secret = params["secret"]?.takeIf { it.isNotBlank() } ?: return null
      val digits = params["digits"]?.toIntOrNull()?.coerceIn(6, 10) ?: 6
      val period = params["period"]?.toIntOrNull()?.coerceIn(15, 120) ?: 30
      val algorithm = when ((params["algorithm"] ?: "SHA1").uppercase()) {
        "SHA256" -> "HmacSHA256"
        "SHA512" -> "HmacSHA512"
        else -> "HmacSHA1"
      }
      val key = base32Decode(secret) ?: return null
      if (key.isEmpty()) return null
      if (trimmed.startsWith("otpauth://steam", ignoreCase = true) ||
        params["encoder"].equals("steam", ignoreCase = true)
      ) {
        return computeSteamCode(key, period, nowMs)
      }
      val counter = (nowMs / 1000L) / period
      val mac = Mac.getInstance(algorithm)
      mac.init(SecretKeySpec(key, algorithm))
      val hash = mac.doFinal(ByteBuffer.allocate(8).putLong(counter).array())
      val offset = hash[hash.size - 1].toInt() and 0x0f
      val binary = ((hash[offset].toInt() and 0x7f) shl 24) or
        ((hash[offset + 1].toInt() and 0xff) shl 16) or
        ((hash[offset + 2].toInt() and 0xff) shl 8) or
        (hash[offset + 3].toInt() and 0xff)
      var modulo = 1L
      repeat(digits) { modulo *= 10L }
      (binary % modulo).toString().padStart(digits, '0')
    } catch (_: Exception) {
      null
    }
  }

  private fun computeSteamCode(key: ByteArray, period: Int, nowMs: Long): String {
    val counter = (nowMs / 1000L) / period
    val mac = Mac.getInstance("HmacSHA1")
    mac.init(SecretKeySpec(key, "HmacSHA1"))
    val hash = mac.doFinal(ByteBuffer.allocate(8).putLong(counter).array())
    val offset = hash[hash.size - 1].toInt() and 0x0f
    val binary = ((hash[offset].toInt() and 0x7f) shl 24) or
      ((hash[offset + 1].toInt() and 0xff) shl 16) or
      ((hash[offset + 2].toInt() and 0xff) shl 8) or
      (hash[offset + 3].toInt() and 0xff)
    var codeInt = binary.toLong() and 0x7fffffffL
    val code = StringBuilder(5)
    repeat(5) {
      code.append(STEAM_CHARS[(codeInt % 26L).toInt()])
      codeInt /= 26L
    }
    return code.toString()
  }

  private fun base32Decode(input: String): ByteArray? {
    val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
    val cleaned = input.trim().replace(" ", "").replace("-", "").trimEnd('=').uppercase()
    if (cleaned.isEmpty()) return null
    var buffer = 0
    var bitsLeft = 0
    val output = ArrayList<Byte>(cleaned.length)
    for (ch in cleaned) {
      val value = alphabet.indexOf(ch)
      if (value < 0) return null
      buffer = (buffer shl 5) or value
      bitsLeft += 5
      if (bitsLeft >= 8) {
        bitsLeft -= 8
        output.add(((buffer shr bitsLeft) and 0xff).toByte())
      }
    }
    return output.toByteArray()
  }
}

/**
 * 自动填充后写入敏感剪贴板并在设定时长后自动清除（期间用户复制其他内容则自动失效）。
 */
object AutofillClipboard {
  private val generation = AtomicInteger(0)
  private val handler = Handler(Looper.getMainLooper())

  fun copySensitive(context: Context, text: String, label: String, clearAfterMs: Long): Boolean {
    return try {
      val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
      val clip = ClipData.newPlainText(label, text)
      clip.description.extras = PersistableBundle().apply {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
          putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        } else {
          putBoolean("android.content.extra.IS_SENSITIVE", true)
        }
      }
      val listener = ClipboardManager.OnPrimaryClipChangedListener {
        generation.incrementAndGet()
      }
      clipboard.addPrimaryClipChangedListener(listener)
      clipboard.setPrimaryClip(clip)
      val expected = generation.get()
      if (clearAfterMs > 0) {
        handler.postDelayed({
          try {
            if (generation.get() <= expected + 1) {
              if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                clipboard.clearPrimaryClip()
              } else {
                clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
              }
            }
          } catch (_: Exception) {
            // 忽略清理异常
          } finally {
            try {
              clipboard.removePrimaryClipChangedListener(listener)
            } catch (_: Exception) {
              // 忽略反注册异常
            }
          }
        }, clearAfterMs)
      } else {
        try {
          clipboard.removePrimaryClipChangedListener(listener)
        } catch (_: Exception) {
          // 忽略反注册异常
        }
      }
      true
    } catch (_: Exception) {
      false
    }
  }
}
