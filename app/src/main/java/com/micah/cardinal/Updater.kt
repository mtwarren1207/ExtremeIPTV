package com.micah.cardinal

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.google.gson.JsonParser
import kotlinx.coroutines.delay
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** What version.json in the ExtremeIPTV-APK repo says is the newest build. */
data class UpdateInfo(val versionCode: Int, val versionName: String, val url: String, val notes: String)

object Updater {
    const val VERSION_URL = "https://raw.githubusercontent.com/mtwarren1207/ExtremeIPTV-APK/main/version.json"

    fun currentVersionCode(ctx: Context): Long = try {
        val p = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else @Suppress("DEPRECATION") p.versionCode.toLong()
    } catch (e: Exception) { Long.MAX_VALUE }

    /** Returns the newer build, or null when up to date or the check fails (never throws). Call off the main thread. */
    fun check(ctx: Context): UpdateInfo? = try {
        val c = URL(VERSION_URL).openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 8000
        val o = JsonParser.parseString(c.inputStream.bufferedReader().use { it.readText() }).asJsonObject
        val info = UpdateInfo(
            o.get("versionCode").asInt,
            o.get("versionName")?.asString ?: "",
            o.get("url").asString,
            o.get("notes")?.asString ?: ""
        )
        if (info.versionCode > currentVersionCode(ctx)) info else null
    } catch (e: Exception) { null }

    /** Downloads the APK to the app's cache. Throws on failure. Call off the main thread. */
    fun download(ctx: Context, info: UpdateInfo, onProgress: (Int) -> Unit): File {
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val out = File(dir, "ExtremeIPTV-${info.versionCode}.apk")
        val c = URL(info.url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 30000
        val total = c.contentLengthLong
        c.inputStream.use { ins ->
            out.outputStream().use { os ->
                val buf = ByteArray(64 * 1024)
                var done = 0L
                var last = -1
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    os.write(buf, 0, n)
                    done += n
                    if (total > 0) {
                        val pct = (done * 100 / total).toInt()
                        if (pct != last) { last = pct; onProgress(pct) }
                    }
                }
            }
        }
        if (out.length() < 1_000_000) { out.delete(); throw IllegalStateException("Download incomplete") }
        return out
    }

    fun canInstall(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 26 || ctx.packageManager.canRequestPackageInstalls()

    /** Opens the Fire TV setting where "Install unknown apps" is allowed for this app. */
    fun openInstallPermission(ctx: Context) {
        val i = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try { ctx.startActivity(i) } catch (e: Exception) {
            try { ctx.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (x: Exception) { }
        }
    }

    /**
     * Installs through Android's PackageInstaller session API. The app copies the APK into the session
     * itself, so the system installer never has to reach back into this app (its content provider) while
     * Fire OS has this app frozen in the background. That reach-back is what left the installer blank.
     */
    fun install(ctx: Context, apk: File) {
        val pi = ctx.packageManager.packageInstaller
        val params = android.content.pm.PackageInstaller.SessionParams(
            android.content.pm.PackageInstaller.SessionParams.MODE_FULL_INSTALL
        )
        params.setSize(apk.length())
        val id = pi.createSession(params)
        pi.openSession(id).use { session ->
            apk.inputStream().use { ins ->
                session.openWrite("update.apk", 0, apk.length()).use { os ->
                    ins.copyTo(os)
                    session.fsync(os)
                }
            }
            val intent = Intent(ctx, UpdateResultReceiver::class.java)
            val flags = android.app.PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 31) android.app.PendingIntent.FLAG_MUTABLE else 0)
            val pending = android.app.PendingIntent.getBroadcast(ctx, id, intent, flags)
            session.commit(pending.intentSender)
        }
    }
}

/** Popup shown at start-up when a newer build exists. [status] is "" / "Downloading 42%" / an error message. */
@Composable
fun UpdateDialog(info: UpdateInfo, status: String, busy: Boolean, onUpdate: () -> Unit, onLater: () -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(200)
        try { first.requestFocus() } catch (e: Exception) { }
    }
    Dialog(onDismissRequest = { if (!busy) onLater() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.width(700.dp), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Update available", style = MaterialTheme.typography.titleLarge)
                Text("Version ${info.versionName} (build ${info.versionCode}) is ready to install.")
                if (info.notes.isNotBlank()) Text(info.notes, style = MaterialTheme.typography.bodyMedium)
                if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = onUpdate, enabled = !busy, modifier = Modifier.focusRequester(first).focusBorder()) {
                        Text(if (busy) "Please wait..." else "Update now")
                    }
                    Button(onClick = onLater, enabled = !busy, modifier = Modifier.focusBorder()) { Text("Later") }
                }
            }
        }
    }
}

/** Receives the installer's answer: opens its confirmation screen, or reports why the install failed. */
class UpdateResultReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(android.content.pm.PackageInstaller.EXTRA_STATUS, -999)
        when (status) {
            android.content.pm.PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = if (Build.VERSION.SDK_INT >= 33)
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                else intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try { context.startActivity(confirm) } catch (e: Exception) {
                        android.widget.Toast.makeText(context, "Could not open the installer: ${e.message}", android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            }
            android.content.pm.PackageInstaller.STATUS_SUCCESS -> { }
            else -> {
                val msg = intent.getStringExtra(android.content.pm.PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "unknown error"
                android.widget.Toast.makeText(context, "Update failed ($status): $msg", android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }
}
