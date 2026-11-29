package com.todo.lite.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import com.todo.lite.R
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.security.MessageDigest

data class UpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val panUrl: String,
    val apkUrl: String,
    val sha256: String,
    val changelog: List<String>,
    val force: Boolean,
)

sealed interface UpdateResult {
    data class Available(val info: UpdateInfo) : UpdateResult
    data class UpToDate(val currentVersionName: String) : UpdateResult
    data class Ignored(val versionName: String) : UpdateResult
    data class Failed(val reason: String) : UpdateResult
}

sealed interface DownloadResult {
    data class Success(val file: File) : DownloadResult
    data class Failed(val reason: String) : DownloadResult
}

enum class InstallResult { STARTED, NEED_PERMISSION, NO_INSTALLER }

/**
 * 检查更新、下载安装包、调起系统安装器。
 * 网络请求全部在后台线程执行，结果通过主线程回调。
 */
class AppUpdater(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val packageInfo by lazy {
        appContext.packageManager.getPackageInfo(appContext.packageName, 0)
    }

    fun currentVersionCode(): Int = PackageInfoCompat.getLongVersionCode(packageInfo).toInt()

    fun currentVersionName(): String = packageInfo.versionName.orEmpty()

    /** 手动/静默检查更新，结果回到主线程。 */
    fun check(callback: (UpdateResult) -> Unit) {
        Thread {
            val result = checkInternal()
            mainHandler.post { callback(result) }
        }.start()
    }

    private fun checkInternal(): UpdateResult {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(VERSION_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/json")
            }
            val code = connection.responseCode
            Log.i(TAG, "update check HTTP $code")
            if (code !in 200..299) {
                return UpdateResult.Failed(str(R.string.update_error_http, code))
            }

            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val remoteCode = json.getInt("versionCode")
            val remoteName = json.getString("versionName").trim()
            val currentCode = currentVersionCode()

            when {
                remoteCode <= currentCode -> UpdateResult.UpToDate(currentVersionName())
                remoteCode == ignoredVersionCode() -> UpdateResult.Ignored(remoteName)
                else -> UpdateResult.Available(
                    UpdateInfo(
                        versionCode = remoteCode,
                        versionName = remoteName,
                        panUrl = json.optString("panUrl").trim(),
                        apkUrl = json.optString("apkUrl").trim(),
                        sha256 = json.optString("sha256").trim(),
                        changelog = readChangelog(json.optJSONArray("changelog")),
                        force = json.optBoolean("force", false),
                    )
                )
            }
        } catch (e: SocketTimeoutException) {
            Log.e(TAG, "update check timeout", e)
            UpdateResult.Failed(str(R.string.update_error_timeout))
        } catch (e: IOException) {
            Log.e(TAG, "update check network error", e)
            UpdateResult.Failed(str(R.string.update_error_network))
        } catch (e: JSONException) {
            Log.e(TAG, "update check invalid json", e)
            UpdateResult.Failed(str(R.string.update_error_data))
        } catch (e: Exception) {
            Log.e(TAG, "update check unknown error", e)
            UpdateResult.Failed(str(R.string.update_error_unknown))
        } finally {
            connection?.disconnect()
        }
    }

    fun ignore(versionCode: Int) {
        prefs.edit().putInt(KEY_IGNORED_VERSION_CODE, versionCode).apply()
    }

    private fun ignoredVersionCode(): Int = prefs.getInt(KEY_IGNORED_VERSION_CODE, -1)

    /** 下载 apk 到应用私有 cache，可选校验 sha256。 */
    fun download(info: UpdateInfo, callback: (DownloadResult) -> Unit) {
        Thread {
            val result = downloadInternal(info)
            mainHandler.post { callback(result) }
        }.start()
    }

    private fun downloadInternal(info: UpdateInfo): DownloadResult {
        if (info.apkUrl.isEmpty()) {
            return DownloadResult.Failed(str(R.string.update_error_no_apk))
        }
        var connection: HttpURLConnection? = null
        val dir = File(appContext.cacheDir, UPDATE_DIR).apply { mkdirs() }
        val target = File(dir, UPDATE_FILE)
        val temp = File(dir, "$UPDATE_FILE.tmp")
        return try {
            connection = (URL(info.apkUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
            }
            val code = connection.responseCode
            Log.i(TAG, "update download HTTP $code")
            if (code !in 200..299) {
                return DownloadResult.Failed(str(R.string.update_error_http, code))
            }
            temp.delete()
            connection.inputStream.use { input ->
                temp.outputStream().use { output -> input.copyTo(output) }
            }
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
            if (info.sha256.isNotEmpty()) {
                val actual = sha256(target)
                if (!actual.equals(info.sha256, ignoreCase = true)) {
                    Log.e(TAG, "update checksum mismatch: expected=${info.sha256}, actual=$actual")
                    target.delete()
                    return DownloadResult.Failed(str(R.string.update_checksum_failed))
                }
            }
            DownloadResult.Success(target)
        } catch (e: SocketTimeoutException) {
            Log.e(TAG, "update download timeout", e)
            DownloadResult.Failed(str(R.string.update_error_timeout))
        } catch (e: IOException) {
            Log.e(TAG, "update download network error", e)
            DownloadResult.Failed(str(R.string.update_error_network))
        } catch (e: Exception) {
            Log.e(TAG, "update download unknown error", e)
            DownloadResult.Failed(str(R.string.update_error_unknown))
        } finally {
            connection?.disconnect()
            temp.delete()
        }
    }

    /** 调起系统安装器；缺少「安装未知应用」权限时跳转授权页。 */
    fun install(file: File): InstallResult {
        if (!appContext.packageManager.canRequestPackageInstalls()) {
            runCatching {
                appContext.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${appContext.packageName}"),
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }.onFailure { Log.e(TAG, "open install permission page failed", it) }
            return InstallResult.NEED_PERMISSION
        }
        val uri = FileProvider.getUriForFile(
            appContext,
            "${appContext.packageName}.fileprovider",
            file,
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            appContext.startActivity(intent)
            InstallResult.STARTED
        } catch (e: Exception) {
            Log.e(TAG, "start installer failed", e)
            InstallResult.NO_INSTALLER
        }
    }

    private fun readChangelog(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        return buildList {
            for (index in 0 until array.length()) {
                val item = array.optString(index).trim()
                if (item.isNotEmpty()) add(item)
            }
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun str(resId: Int, vararg args: Any): String =
        if (args.isEmpty()) appContext.getString(resId) else appContext.getString(resId, *args)

    private companion object {
        const val TAG = "AppUpdate"
        const val VERSION_URL =
            "https://takegai-update.oss-cn-hangzhou.aliyuncs.com/jinrishi/version.json"
        const val CONNECT_TIMEOUT_MS = 5_000
        const val READ_TIMEOUT_MS = 8_000
        const val PREFS_NAME = "update_prefs"
        const val KEY_IGNORED_VERSION_CODE = "ignored_version_code"
        const val UPDATE_DIR = "updates"
        const val UPDATE_FILE = "jinrishi-update.apk"
    }
}
