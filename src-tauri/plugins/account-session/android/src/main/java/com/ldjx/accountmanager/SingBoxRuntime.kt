package com.ldjx.accountmanager

import android.app.Activity
import android.os.Build
import java.io.File
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * In-app sing-box runtime support (Android).
 *
 * The sing-box core is bundled as an asset (`sing-box-<abi>`, placed there
 * by scripts/sync-android-resources.mjs) and extracted to the app's private
 * files dir on first use, where it is executable. The Rust runtime spawns
 * it exactly like the desktop sidecar (`sing-box run -c <config>`), with
 * only localhost `mixed` inbounds — no TUN, no VpnService, no system
 * traffic. WireGuard runs through sing-box's userspace implementation, so
 * no privilege is needed.
 */
internal object SingBoxRuntime {
  private val abiAssetNames = mapOf(
    "arm64-v8a" to "sing-box-arm64",
    "armeabi-v7a" to "sing-box-armv7",
    "x86_64" to "sing-box-amd64",
    "x86" to "sing-box-386",
  )

  private fun sha256(input: InputStream): ByteArray {
    val digest = MessageDigest.getInstance("SHA-256")
    DigestInputStream(input, digest).use { stream ->
      val buffer = ByteArray(8192)
      while (stream.read(buffer) != -1) {
        // DigestInputStream updates the hash as bytes are read.
      }
    }
    return digest.digest()
  }

  @Synchronized
  fun ensureBinary(activity: Activity): Result<String> = runCatching {
    val assetName = Build.SUPPORTED_ABIS.firstNotNullOfOrNull { abiAssetNames[it] }
      ?: error("Unsupported device ABI: ${Build.SUPPORTED_ABIS.joinToString()}")
    val dest = File(activity.filesDir, "sing-box")
    val expected = sha256(activity.assets.open(assetName))
    if (dest.isFile && dest.canExecute() && expected.contentEquals(sha256(dest.inputStream()))) {
      return@runCatching dest.absolutePath
    }

    val candidate = File.createTempFile("sing-box-", ".tmp", activity.filesDir)
    try {
      activity.assets.open(assetName).use { input ->
        candidate.outputStream().use { output -> input.copyTo(output) }
      }
      check(expected.contentEquals(sha256(candidate.inputStream()))) { "sing-box extraction hash mismatch" }
      check(candidate.setExecutable(true, true)) { "Failed to mark sing-box executable" }
      val proc = ProcessBuilder(candidate.absolutePath, "version")
        .redirectErrorStream(true)
        .start()
      if (!proc.waitFor(10, TimeUnit.SECONDS) || proc.exitValue() != 0) {
        proc.destroyForcibly()
        error("sing-box core does not run on this device")
      }
      check(candidate.renameTo(dest)) { "Failed to install sing-box core ($assetName)" }
      dest.absolutePath
    } finally {
      candidate.delete()
    }
  }
}
