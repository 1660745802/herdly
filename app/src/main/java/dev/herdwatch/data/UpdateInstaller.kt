package dev.herdwatch.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import dev.herdwatch.R
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Replacing our own APK needs three platform things the ViewModel must not know about: a
 * network download into a place the installer can read, the "install unknown apps" grant, and
 * handing the file to the system installer.
 *
 * It is an interface so the update flow can be unit tested without an Android context, and so the
 * ViewModel keeps the same shape as [dev.herdwatch.ui.TerminalController]: state out, side effects
 * injected.
 */
interface UpdateInstaller {

    /** Whether Herdly may launch the package installer for a file it downloaded. */
    fun canInstall(): Boolean

    /** Sends the user to the per-app "install unknown apps" screen. */
    fun requestInstallPermission()

    /**
     * Downloads [url] and returns the APK on disk, reporting whole-percent progress.
     *
     * Throws [IOException] with a user-facing reason when the transfer fails, [InvalidApkException]
     * when the bytes are not a Herdly build.
     */
    suspend fun download(url: String, version: String, onProgress: (Int) -> Unit): File

    /** Hands [file] to the system installer. Throws [InvalidApkException] when it is not ours. */
    fun install(file: File)
}

/** The downloaded file is not an installable Herdly build; [message] is user-facing. */
class InvalidApkException(message: String) : Exception(message)

/**
 * Download-then-install without leaving the app.
 *
 * The file goes to `cacheDir/update` and is shared with the system installer through a
 * [FileProvider]: handing out a `file://` URI throws on API 24+, and the installer runs in another
 * process, so it needs an explicit read grant.
 */
class AndroidUpdateInstaller(private val context: Context) : UpdateInstaller {

    override fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    override fun requestInstallPermission() {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // Some OEM builds ship the screen without the per-app fragment; fall back to the list.
        runCatching { context.startActivity(intent) }.onFailure {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }
    }

    override suspend fun download(url: String, version: String, onProgress: (Int) -> Unit): File =
        withContext(Dispatchers.IO) {
            val directory = File(context.cacheDir, "update").apply { mkdirs() }
            val safeVersion = version.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "latest" }
            val target = File(directory, "herdly-$safeVersion.apk")
            target.delete()
            val connection = openTrustedDownload(url)
            try {
                val code = connection.responseCode
                if (code !in 200..299) throw IOException(context.getString(R.string.update_err_http, code))
                val total = connection.contentLengthLong
                if (total > MAX_APK_BYTES) throw IOException(context.getString(R.string.update_err_too_large))
                var written = 0L
                var lastPercent = -1
                val deadline = System.currentTimeMillis() + TOTAL_TIMEOUT_MS
                connection.inputStream.use { input ->
                    target.outputStream().use { output ->
                        val buffer = ByteArray(32 * 1024)
                        while (true) {
                            if (System.currentTimeMillis() > deadline) throw IOException(context.getString(R.string.update_err_timeout))
                            val read = input.read(buffer)
                            if (read < 0) break
                            written += read
                            if (written > MAX_APK_BYTES) throw IOException(context.getString(R.string.update_err_too_large))
                            output.write(buffer, 0, read)
                            if (total > 0) {
                                val percent = ((written * 100) / total).toInt().coerceIn(0, 100)
                                if (percent != lastPercent) {
                                    lastPercent = percent
                                    onProgress(percent)
                                }
                            }
                        }
                    }
                }
                if (total >= 0 && written != total) throw IOException(context.getString(R.string.update_err_short_read))
                // Verify inside the try block so a tampered or corrupted APK is deleted immediately.
                verify(target)
                // Prune older downloaded APKs once the new one has passed signature verification.
                directory.listFiles { f -> f.isFile && f.name.endsWith(".apk") && f.name != target.name }
                    ?.forEach { it.delete() }
            } catch (t: Throwable) {
                target.delete()
                throw t
            } finally {
                connection.disconnect()
            }
            target
        }

    /** Follows up to 5 HTTPS redirects while pinning every hop to GitHub's official download hosts. */
    private fun openTrustedDownload(initialUrl: String): HttpURLConnection {
        var current = initialUrl
        repeat(MAX_REDIRECTS + 1) {
            requireTrustedUpdateUrl(current)
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = false
                requestMethod = "GET"
                setRequestProperty("Accept", "application/octet-stream")
                setRequestProperty("User-Agent", "Herdly")
            }
            val code = conn.responseCode
            if (code in 301..303 || code == 307 || code == 308) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) throw IOException(context.getString(R.string.update_err_http, code))
                current = URL(URL(current), location).toString()
            } else {
                return conn
            }
        }
        throw IOException(context.getString(R.string.update_err_too_many_redirects))
    }

    override fun install(file: File) {
        verify(file)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, APK_MIME)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    /**
     * Refuses anything that is not a newer Herdly build.
     *
     * A failed CDN response saved as `.apk` would otherwise reach the system installer and show the
     * user a parse error, and an older asset (or someone else's APK) must not be offered at all.
     */
    private fun verify(file: File) {
        if (!file.isFile || file.length() == 0L) {
            throw InvalidApkException(context.getString(R.string.update_bad_apk))
        }
        val flags = signingFlags()
        val info = context.packageManager.getPackageArchiveInfo(file.absolutePath, flags)
        if (info == null || info.packageName != context.packageName) {
            throw InvalidApkException(context.getString(R.string.update_bad_apk))
        }
        val mine = runCatching {
            context.packageManager.getPackageInfo(context.packageName, flags)
        }.getOrNull()
        val installed = mine?.versionCodeLong() ?: 0L
        if (info.versionCodeLong() <= installed) {
            throw InvalidApkException(context.getString(R.string.update_older_apk))
        }
        // Package name and version code are claims any file can make. The signature is the only
        // thing that proves the bytes came from whoever built what is installed, so a replaced
        // release asset never reaches the installer UI. The platform would refuse the update
        // anyway; refusing here means the user sees a reason instead of a cryptic install failure.
        // Fails closed. The old `mine != null &&` skipped the check precisely when this build's own
        // certificate could not be read — the one case where we cannot prove the download is ours.
        if (mine == null || !sameSigner(mine, info)) {
            throw InvalidApkException(context.getString(R.string.update_bad_signature))
        }
    }

    /** Signing certificates are only returned when the caller asks for them (API 28+). */
    private fun signingFlags(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }

    /**
     * Same signer, allowing for a key rotation: a package that declares signing lineage is signed
     * by its newest certificate, which is what the installed build reports.
     */
    private fun sameSigner(installed: PackageInfo, candidate: PackageInfo): Boolean {
        val ours = certificates(installed)
        val theirs = certificates(candidate)
        if (ours.isEmpty() || theirs.isEmpty()) return false
        return theirs.any { it in ours }
    }

    private fun certificates(info: PackageInfo): Set<String> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signing: SigningInfo = info.signingInfo ?: return emptySet()
            val history = if (signing.hasMultipleSigners()) {
                signing.apkContentsSigners
            } else {
                signing.signingCertificateHistory ?: signing.apkContentsSigners
            }
            return history.orEmpty().map { it.fingerprint() }.toSet()
        }
        @Suppress("DEPRECATION")
        return info.signatures.orEmpty().map { it.fingerprint() }.toSet()
    }

    private fun Signature.fingerprint(): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(toByteArray())
            .joinToString("") { "%02x".format(it) }

    /**
     * `PackageInfo.longVersionCode` only exists from API 28 while the app supports API 26.
     * Without this branch the comparison silently reads the low 32 bits on older systems.
     */
    private fun PackageInfo.versionCodeLong(): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            longVersionCode
        } else {
            @Suppress("DEPRECATION")
            versionCode.toLong()
        }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 20_000
        const val READ_TIMEOUT_MS = 30_000
        const val MAX_REDIRECTS = 5
        /** Whole-transfer ceiling: a slow-drip peer cannot keep the progress bar alive forever. */
        const val TOTAL_TIMEOUT_MS = 10 * 60 * 1000L
        const val MAX_APK_BYTES = 200L * 1024 * 1024
        const val APK_MIME = "application/vnd.android.package-archive"
    }
}

private val TRUSTED_UPDATE_HOSTS = setOf(
    "github.com",
    "objects.githubusercontent.com",
    "release-assets.githubusercontent.com",
)

/** Rejects non-HTTPS or off-origin URLs before opening a network connection for self-updates. */
internal fun requireTrustedUpdateUrl(url: String) {
    val parsed = try {
        URL(url)
    } catch (e: Exception) {
        throw IOException("untrusted update url", e)
    }
    val host = parsed.host.lowercase()
    if (!parsed.protocol.equals("https", ignoreCase = true) || host !in TRUSTED_UPDATE_HOSTS) {
        throw IOException("untrusted update host: $host")
    }
}
