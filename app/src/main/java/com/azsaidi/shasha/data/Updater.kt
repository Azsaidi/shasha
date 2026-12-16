package com.azsaidi.shasha.data

import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.util.Log
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import com.azsaidi.shasha.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/** Checks GitHub for a newer release of the app, downloads the APK and hands it to Android's installer. */
object Updater {
    /** Newest releases first. Windows releases live in the same repo, so pick the newest with an APK. */
    private const val RELEASES = "https://api.github.com/repos/Azsaidi/shasha/releases?per_page=30"

    data class Release(val version: String, val apkUrl: String, val size: Long)

    sealed interface State {
        data object Idle : State
        data object Checking : State
        data class UpToDate(val version: String) : State
        data class Available(val release: Release) : State
        data class Downloading(val release: Release, val fraction: Float?) : State
        /** Android wants the "install unknown apps" permission for Shasha first. */
        data class NeedsPermission(val file: File) : State
        /** A downloaded update that Android (before 12) can't install without a question: ours first, with "Later". */
        data class Ready(val version: String, val file: File) : State
        data class Failed(val message: String) : State
    }

    var state by mutableStateOf<State>(State.Idle)
        private set

    val currentVersion: String get() = BuildConfig.VERSION_NAME

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    fun dismiss() {
        state = State.Idle
    }

    // ------------------------------------------------------------ automatic updates

    private const val TAG = "ShashaUpdate"
    /** While the app stays open, how often it looks again (it always looks when it starts). */
    private const val CHECK_EVERY = 6 * 60 * 60 * 1000L
    /** When this run of the app last looked (not saved: every start looks). */
    private var lastAutoCheck = 0L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var autoJob: Job? = null

    /** A downloaded update waiting to be installed. */
    private var pending: File? = null
    private var pendingVersion: String = ""
    /** Android wants the user to confirm the pending update: ask at the next calm moment. */
    private var askToInstall = false

    /** True while one of the app's screens is on show (kept by [App]). */
    var inForeground = false
        internal set

    /**
     * The main screen is showing (the app opened, or back from the player): the moment to look
     * for a new version, or to ask about one that is ready.
     */
    fun onHomeShown(context: Context) {
        val file = pending
        if (file != null && askToInstall && file.exists() && Store.autoInstallUpdates) {
            askToInstall = false
            // Not Android's own install box straight away: it covered the app as it opened from the
            // TV home screen. Our question, where "Later" goes on into the app.
            if (state is State.Idle || state is State.UpToDate || state is State.Failed) state = State.Ready(pendingVersion, file)
            return
        }
        if (!Store.autoCheckUpdates) {
            Log.i(TAG, "automatic check is off")
            return
        }
        if (autoJob?.isActive == true) return
        if (state !is State.Idle && state !is State.UpToDate && state !is State.Failed) return
        if (lastAutoCheck != 0L && System.currentTimeMillis() - lastAutoCheck < CHECK_EVERY) return
        lastAutoCheck = System.currentTimeMillis()
        Log.i(TAG, "checking for a new version (have $currentVersion)")
        val app = context.applicationContext
        autoJob = scope.launch { autoCheck(app) }
    }

    /** The app went to the background: install a downloaded update now, out of the way. */
    fun onBackground(context: Context) {
        val file = pending ?: return
        if (!Store.autoInstallUpdates || !file.exists()) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !canInstall(context)) {
            // Only Android 12+ can update without asking; ask when the app is next opened.
            askToInstall = true
            return
        }
        Log.i(TAG, "installing ${file.name} in the background")
        runCatching { installWithSession(context.applicationContext, file, quiet = true) }
            .onFailure { askToInstall = true }
    }

    private suspend fun autoCheck(context: Context) {
        val release = try {
            withContext(Dispatchers.IO) { runCatching { fromApi() }.getOrElse { latestWithoutApi() } }
        } catch (e: Exception) {
            Log.w(TAG, "check failed: ${e.message}")
            return
        }
        if (!isNewer(release.version, currentVersion)) {
            Log.i(TAG, "up to date ($currentVersion)")
            return
        }
        if (!Store.autoInstallUpdates) {
            // Just tell: the usual "Update available" question.
            if (state is State.Idle || state is State.UpToDate || state is State.Failed) state = State.Available(release)
            return
        }
        Log.i(TAG, "downloading ${release.version}")
        val file = try {
            fetch(context, release) {}
        } catch (e: Exception) {
            Log.w(TAG, "download failed: ${e.message}")
            return
        }
        pending = file
        pendingVersion = release.version
        Log.i(TAG, "downloaded ${release.version}; installs when the app is left${if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) " (asks next time it opens)" else ""}")
        if (!inForeground) onBackground(context) else if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) askToInstall = true
    }

    private fun canInstall(context: Context) =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    /** From [UpdateReceiver]: how an install went. */
    internal fun onInstallStatus(context: Context, status: Int, message: String?, confirm: Intent?, quiet: Boolean) {
        Log.i(TAG, "install status $status ${message.orEmpty()} quiet=$quiet")
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                if (confirm != null && inForeground) {
                    // Android's own "Do you want to update?" question.
                    runCatching { context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        .onFailure { askToInstall = true }
                    if (!quiet) state = State.Idle
                } else {
                    askToInstall = true
                }
            }
            PackageInstaller.STATUS_SUCCESS -> state = State.Idle
            else -> {
                if (!quiet) state = State.Failed(message ?: "install failed ($status)")
            }
        }
    }

    /** "1.0.20" > "1.0.19"; compares number by number. */
    private fun isNewer(candidate: String, current: String): Boolean {
        val a = candidate.trimStart('v', 'V').split('.').map { it.toIntOrNull() ?: 0 }
        val b = current.trimStart('v', 'V').split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /**
     * Without GitHub's API (which allows only 60 checks an hour per connection and then answers
     * 403): the "latest release" page redirects to the newest Android release (Windows releases
     * are never marked latest), and the APK's address follows from its tag.
     */
    private fun latestWithoutApi(): Release {
        val request = Request.Builder()
            .url("https://github.com/Azsaidi/shasha/releases/latest")
            .header("User-Agent", "Shasha/$currentVersion")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IllegalStateException("HTTP ${response.code}")
            val tag = response.request.url.pathSegments.lastOrNull().orEmpty()
            if (!tag.startsWith("v")) throw IllegalStateException("no release found")
            val version = tag.trimStart('v', 'V')
            return Release(version, "https://github.com/Azsaidi/shasha/releases/download/$tag/Shasha-$version.apk", 0)
        }
    }

    suspend fun check() {
        state = State.Checking
        state = try {
            val release = withContext(Dispatchers.IO) {
                runCatching { fromApi() }.getOrElse { latestWithoutApi() }
            }
            if (isNewer(release.version, currentVersion)) State.Available(release) else State.UpToDate(currentVersion)
        } catch (e: Exception) {
            State.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun fromApi(): Release {
        val request = Request.Builder()
            .url(RELEASES)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "Shasha/$currentVersion")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IllegalStateException("HTTP ${response.code}")
            val releases = org.json.JSONArray(response.body?.string().orEmpty())
            for (r in 0 until releases.length()) {
                val json = releases.getJSONObject(r)
                if (json.optBoolean("draft") || json.optBoolean("prerelease")) continue
                val tag = json.optString("tag_name")
                if (!tag.startsWith("v")) continue
                val assets = json.optJSONArray("assets") ?: continue
                for (i in 0 until assets.length()) {
                    val asset = assets.getJSONObject(i)
                    if (asset.optString("name").endsWith(".apk", ignoreCase = true)) {
                        return Release(tag.trimStart('v', 'V'), asset.optString("browser_download_url"), asset.optLong("size"))
                    }
                }
            }
            throw IllegalStateException("no APK in the releases")
        }
    }

    /** Downloads the APK into the cache, reporting progress (0..1, or null if the size is unknown). */
    private suspend fun fetch(context: Context, release: Release, progress: (Float?) -> Unit): File =
        withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            val out = File(dir, "Shasha-${release.version}.apk")
            val request = Request.Builder().url(release.apkUrl).header("User-Agent", "Shasha/$currentVersion").build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IllegalStateException("HTTP ${response.code}")
                val body = response.body ?: throw IllegalStateException("empty download")
                val total = body.contentLength().takeIf { it > 0 } ?: release.size
                var done = 0L
                var lastShown = 0L
                body.byteStream().use { input ->
                    out.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            coroutineContext.ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            output.write(buffer, 0, n)
                            done += n
                            if (done - lastShown > 256 * 1024) {
                                lastShown = done
                                val fraction = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null
                                withContext(Dispatchers.Main) { progress(fraction) }
                            }
                        }
                    }
                }
            }
            out
        }

    /** Downloads the update (showing progress), then opens the installer. */
    suspend fun download(context: Context, release: Release) {
        state = State.Downloading(release, 0f)
        try {
            val file = fetch(context, release) { state = State.Downloading(release, it) }
            install(context, file)
        } catch (e: kotlinx.coroutines.CancellationException) {
            state = State.Idle
            throw e
        } catch (e: Exception) {
            state = State.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    fun install(context: Context, file: File) {
        if (!canInstall(context)) {
            state = State.NeedsPermission(file)
            return
        }
        // Android's package installer session: Shasha becomes the app's installer, which lets
        // later updates install without a question on Android 12+.
        if (runCatching { installWithSession(context.applicationContext, file, quiet = false) }.isSuccess) {
            state = State.Idle
            return
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        state = try {
            context.startActivity(intent)
            State.Idle
        } catch (e: ActivityNotFoundException) {
            State.Failed(e.message ?: "no installer")
        }
    }

    /** Hands the APK to Android's package installer; the outcome arrives at [UpdateReceiver]. */
    private fun installWithSession(context: Context, file: File, quiet: Boolean) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                file.inputStream().use { input ->
                    session.openWrite("shasha.apk", 0, file.length()).use { output ->
                        input.copyTo(output)
                        session.fsync(output)
                    }
                }
                val intent = Intent(context, UpdateReceiver::class.java).putExtra(UpdateReceiver.EXTRA_QUIET, quiet)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
                session.commit(PendingIntent.getBroadcast(context, id, intent, flags).intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        }
    }

    /** Opens the system screen where "Allow from this source" is turned on for Shasha. */
    fun openInstallPermission(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
            .onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
    }
}

/** Receives the outcome of an update handed to Android's package installer. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        @Suppress("DEPRECATION")
        val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        Updater.onInstallStatus(
            context,
            status,
            intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE),
            confirm,
            intent.getBooleanExtra(EXTRA_QUIET, false),
        )
    }

    companion object {
        const val EXTRA_QUIET = "quiet"
    }
}
