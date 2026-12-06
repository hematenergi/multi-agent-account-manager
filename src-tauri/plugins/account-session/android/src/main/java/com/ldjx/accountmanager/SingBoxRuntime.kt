package com.ldjx.accountmanager

import android.app.Activity
import android.os.Build
import java.io.File
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

/** Runs the sing-box executable Android installed from the current APK. */
internal object SingBoxRuntime {
  private const val CORE = "libsing-box.so"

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
    val info = activity.applicationInfo
    val binary = File(info.nativeLibraryDir, CORE)
    check(binary.isFile && binary.canExecute()) { "The APK did not install an executable sing-box core" }
    val installedHash = sha256(binary.inputStream())
    val apkPaths = listOf(info.sourceDir) + info.splitSourceDirs.orEmpty()
    val matchesApk = apkPaths.any { apkPath ->
      ZipFile(apkPath).use { apk ->
        Build.SUPPORTED_ABIS.any { abi ->
          val entry = apk.getEntry("lib/$abi/$CORE")
          entry != null && installedHash.contentEquals(sha256(apk.getInputStream(entry)))
        }
      }
    }
    check(matchesApk) { "Installed sing-box core does not match the current APK" }

    val proc = ProcessBuilder(binary.absolutePath, "version")
      .redirectErrorStream(true)
      .start()
    if (!proc.waitFor(10, TimeUnit.SECONDS) || proc.exitValue() != 0) {
      proc.destroyForcibly()
      error("sing-box core does not run on this device")
    }
    binary.absolutePath
  }
}
