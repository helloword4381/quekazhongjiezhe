package com.warmguard.checkin.update

import android.app.Application
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class UpdateInfo(
    val hasUpdate: Boolean = false,
    val versionName: String = "",
    val versionCode: Int = 0,
    val md5: String = "",
    val downloadUrl: String = "",
)

enum class UpdateState { IDLE, CHECKING, AVAILABLE, DOWNLOADING, DOWNLOADED }

/**
 * 自动更新：
 * - 从 GitHub 仓库 release/version.json 检查新版本（ghfast → jsDelivr → raw 三级源）
 * - 断点续传下载 release/QuKaZhongJieZhe.apk 并校验 MD5
 * - 通过 FileProvider 调起系统安装器覆盖安装（同签名，保留数据）
 */
class UpdateManager private constructor(context: Context) {

    private val ctx: Context = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = Handler(Looper.getMainLooper())

    private val _updateInfo = MutableStateFlow(UpdateInfo())
    val updateInfo: StateFlow<UpdateInfo> = _updateInfo.asStateFlow()

    private val _updateState = MutableStateFlow(UpdateState.IDLE)
    val updateState: StateFlow<UpdateState> = _updateState.asStateFlow()

    private val _downloadProgress = MutableStateFlow(0)
    val downloadProgress: StateFlow<Int> = _downloadProgress.asStateFlow()

    private var downloadJob: Job? = null

    fun currentVersionName(): String {
        return try {
            val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            pi.versionName ?: "0.0.0"
        } catch (_: Exception) {
            "0.0.0"
        }
    }

    private fun currentVersionCode(): Int {
        return try {
            val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pi.longVersionCode.toInt()
            } else {
                @Suppress("DEPRECATION")
                pi.versionCode
            }
        } catch (_: Exception) {
            0
        }
    }

    private fun isNewer(remoteName: String, remoteCode: Int): Boolean {
        val curCode = currentVersionCode()
        if (remoteCode > 0 && curCode > 0) return remoteCode > curCode
        return isNewerVersion(remoteName, currentVersionName())
    }

    private fun isNewerVersion(remote: String, current: String): Boolean {
        val rParts = remote.split(".").map { it.toIntOrNull() ?: 0 }
        val cParts = current.split(".").map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(rParts.size, cParts.size)) {
            val r = rParts.getOrElse(i) { 0 }
            val c = cParts.getOrElse(i) { 0 }
            if (r != c) return r > c
        }
        return false
    }

    private fun toast(msg: String) {
        main.post {
            try {
                Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {
            }
        }
    }

    // ---------- 检查更新 ----------

    /** 启动时静默检查，不打扰、不弹失败提示 */
    fun silentCheck() {
        if (_updateState.value != UpdateState.IDLE) return
        scope.launch {
            try {
                val json = fetchVersionJson() ?: return@launch
                val remoteName = json.optString("versionName")
                val remoteCode = json.optInt("versionCode", 0)
                if (isNewer(remoteName, remoteCode)) {
                    _updateInfo.value = UpdateInfo(
                        hasUpdate = true,
                        versionName = remoteName,
                        versionCode = remoteCode,
                        md5 = json.optString("md5"),
                        downloadUrl = json.optString("downloadUrl"),
                    )
                    if (_updateState.value == UpdateState.IDLE) {
                        _updateState.value = UpdateState.AVAILABLE
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    /** 手动检查：显示检查中弹窗，结果用 Toast 反馈 */
    fun checkManual() {
        val st = _updateState.value
        if (st == UpdateState.CHECKING || st == UpdateState.DOWNLOADING) return
        _updateState.value = UpdateState.CHECKING
        scope.launch {
            try {
                val json = fetchVersionJson()
                if (json == null) {
                    _updateState.value = UpdateState.IDLE
                    toast("检查更新失败，请检查网络")
                    return@launch
                }
                val remoteName = json.optString("versionName")
                val remoteCode = json.optInt("versionCode", 0)
                val hasNew = isNewer(remoteName, remoteCode)
                _updateInfo.value = UpdateInfo(
                    hasUpdate = hasNew,
                    versionName = remoteName,
                    versionCode = remoteCode,
                    md5 = json.optString("md5"),
                    downloadUrl = json.optString("downloadUrl"),
                )
                _updateState.value = if (hasNew) UpdateState.AVAILABLE else UpdateState.IDLE
                if (!hasNew) toast("已是最新版本 v${currentVersionName()}")
            } catch (_: Exception) {
                _updateInfo.value = UpdateInfo()
                _updateState.value = UpdateState.IDLE
                toast("检查更新失败，请检查网络")
            }
        }
    }

    private fun fetchVersionJson(): JSONObject? {
        for (urlStr in VERSION_URLS) {
            var conn: HttpURLConnection? = null
            try {
                conn = URL(urlStr).openConnection() as HttpURLConnection
                conn.connectTimeout = 6000
                conn.readTimeout = 6000
                conn.setRequestProperty("User-Agent", USER_AGENT)
                conn.instanceFollowRedirects = true
                if (conn.responseCode in 200..299) {
                    val text = conn.inputStream.bufferedReader().use { it.readText() }
                    if (text.trimStart().startsWith("{")) return JSONObject(text)
                }
            } catch (_: Exception) {
            } finally {
                try {
                    conn?.disconnect()
                } catch (_: Exception) {
                }
            }
        }
        return null
    }

    // ---------- 下载 ----------

    private data class DownloadResult(val conn: HttpURLConnection, val totalSize: Long, val startOffset: Long)

    /** 打开下载连接；支持 Range 续传。服务器忽略 Range 时自动删除临时文件并从 0 重新下载 */
    private fun openDownload(url: String, tmpFile: File, existing: Long, withRange: Boolean): DownloadResult? {
        var conn: HttpURLConnection? = null
        try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.instanceFollowRedirects = true
            val useRange = withRange && existing > 0
            if (useRange) conn.setRequestProperty("Range", "bytes=$existing-")
            conn.connect()
            val code = conn.responseCode
            if (useRange) {
                if (code == HttpURLConnection.HTTP_PARTIAL) {
                    val range = conn.getHeaderField("Content-Range")
                    val total = range?.substringAfter("/", "")?.trim()?.toLongOrNull() ?: -1L
                    return DownloadResult(conn, total, existing)
                }
                // 服务器不支持 Range 或返回错误：删除临时文件，从 0 重试一次
                conn.disconnect()
                if (tmpFile.exists()) tmpFile.delete()
                return if (code == HttpURLConnection.HTTP_OK || code == 416) {
                    openDownload(url, tmpFile, 0L, false)
                } else {
                    null
                }
            }
            if (code in 200..299) {
                return DownloadResult(conn, conn.contentLengthLong, 0L)
            }
            conn.disconnect()
            return null
        } catch (_: Exception) {
            try {
                conn?.disconnect()
            } catch (_: Exception) {
            }
            return null
        }
    }

    fun download() {
        val info = _updateInfo.value
        val ctxFile = ctx.cacheDir
        val finalFile = File(ctxFile, APK_FILENAME)
        val tmpFile = File(ctxFile, APK_TMP)
        val expectedMd5 = info.md5

        // 已下载完整且 MD5 匹配，直接进入安装确认
        if (finalFile.exists() && verifyMd5(finalFile, expectedMd5)) {
            _downloadProgress.value = 100
            _updateState.value = UpdateState.DOWNLOADED
            return
        }
        if (_updateState.value == UpdateState.DOWNLOADING) return
        _updateProgress(0)
        _updateState.value = UpdateState.DOWNLOADING

        val urlSet = LinkedHashSet<String>()
        if (info.downloadUrl.isNotBlank()) urlSet.add(info.downloadUrl)
        urlSet.addAll(APK_URLS)

        downloadJob = scope.launch {
            var downloadedBytes = if (tmpFile.exists()) tmpFile.length() else 0L
            val urls = urlSet.toList()
            for (url in urls) {
                if (!isActiveJob()) return@launch
                var conn: HttpURLConnection? = null
                try {
                    // 先尝试续传
                    val result = openDownload(url, tmpFile, downloadedBytes, true) ?: continue
                    conn = result.conn
                    val start = result.startOffset
                    if (start == 0L) downloadedBytes = 0L

                    val input = conn.inputStream
                    val raf = RandomAccessFile(tmpFile, "rw")
                    raf.setLength(start)
                    raf.seek(start)

                    val digest = if (expectedMd5.isNotBlank()) MessageDigest.getInstance("MD5") else null
                    if (digest != null && start > 0) {
                        FileInputStream(tmpFile).use { fis ->
                            val buf = ByteArray(8192)
                            var remaining = start
                            while (remaining > 0) {
                                val n = fis.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                                if (n <= 0) break
                                digest.update(buf, 0, n)
                                remaining -= n
                            }
                        }
                    }

                    val buffer = ByteArray(8192)
                    var totalRead = start
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        raf.write(buffer, 0, n)
                        totalRead += n
                        digest?.update(buffer, 0, n)
                        if (result.totalSize > 0) {
                            val p = ((totalRead * 100) / result.totalSize).toInt().coerceIn(0, 99)
                            if (p != _downloadProgress.value) _updateProgress(p)
                        }
                    }
                    raf.close()
                    input.close()
                    conn.disconnect()

                    if (digest != null) {
                        val actual = digest.digest().joinToString("") { "%02x".format(it) }
                        if (!actual.equals(expectedMd5, ignoreCase = true)) {
                            tmpFile.delete()
                            downloadedBytes = 0L
                            _updateProgress(0)
                            continue
                        }
                    }

                    if (finalFile.exists()) finalFile.delete()
                    if (!tmpFile.renameTo(finalFile)) {
                        tmpFile.copyTo(finalFile, overwrite = true)
                        tmpFile.delete()
                    }
                    _updateProgress(100)
                    _updateState.value = UpdateState.DOWNLOADED
                    toast("新版本已下载，点击安装")
                    return@launch
                } catch (_: Exception) {
                    try {
                        conn?.disconnect()
                    } catch (_: Exception) {
                    }
                    downloadedBytes = if (tmpFile.exists()) tmpFile.length() else 0L
                }
            }

            _updateState.value = UpdateState.AVAILABLE
            _updateProgress(0)
            toast("下载失败，请稍后重试或检查网络")
        }
    }

    private fun isActiveJob(): Boolean = downloadJob?.isActive != false

    private fun _updateProgress(p: Int) {
        _downloadProgress.value = p.coerceIn(0, 100)
    }

    private fun verifyMd5(file: File, expected: String): Boolean {
        if (expected.isBlank() || !file.exists()) return false
        return try {
            val digest = MessageDigest.getInstance("MD5")
            FileInputStream(file).use { fis ->
                val buf = ByteArray(8192)
                while (true) {
                    val n = fis.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            actual.equals(expected, ignoreCase = true)
        } catch (_: Exception) {
            false
        }
    }

    // ---------- 安装 / 关闭 ----------

    fun install() {
        val file = File(ctx.cacheDir, APK_FILENAME)
        if (!file.exists()) {
            toast("安装文件不存在，请重新下载")
            _updateState.value = UpdateState.AVAILABLE
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !ctx.packageManager.canRequestPackageInstalls()
        ) {
            try {
                ctx.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${ctx.packageName}")
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Exception) {
            }
            toast("请先允许“安装未知应用”，返回后再点立即安装")
            return
        }

        try {
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                clipData = ClipData.newUri(ctx.contentResolver, "apk", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            _updateState.value = UpdateState.IDLE
            ctx.startActivity(intent)
        } catch (_: Exception) {
            try {
                val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
                val intent = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
                    data = uri
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
                    putExtra(Intent.EXTRA_RETURN_RESULT, false)
                }
                _updateState.value = UpdateState.IDLE
                ctx.startActivity(intent)
            } catch (_: Exception) {
                _updateState.value = UpdateState.DOWNLOADED
                toast("安装失败，请稍后重试")
            }
        }
    }

    /** 关闭“发现新版本”弹窗（不删除已缓存的文件） */
    fun ignore() {
        if (_updateState.value == UpdateState.AVAILABLE) _updateState.value = UpdateState.IDLE
    }

    /** 稍后安装：保留已下载的 APK，下次启动静默检查时会重新提示 */
    fun postpone() {
        if (_updateState.value == UpdateState.DOWNLOADED) _updateState.value = UpdateState.IDLE
    }

    /** 取消更新：删除已下载 / 临时文件 */
    fun discardDownload() {
        downloadJob?.cancel()
        downloadJob = null
        try {
            File(ctx.cacheDir, APK_FILENAME).delete()
            File(ctx.cacheDir, APK_TMP).delete()
        } catch (_: Exception) {
        }
        _updateProgress(0)
        _updateState.value = UpdateState.IDLE
    }

    companion object {
        private const val APK_FILENAME = "update.apk"
        private const val APK_TMP = "update.apk.tmp"
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 15; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36"
        private const val REPO = "helloword4381/quekazhongjiezhe"
        private const val BRANCH = "main"

        // raw 最新；jsDelivr 适合国内网络（可能有缓存，MD5 校验会拦住旧文件）；ghfast 作为备用代理
        private val VERSION_URLS = listOf(
            "https://raw.githubusercontent.com/$REPO/$BRANCH/release/version.json",
            "https://cdn.jsdelivr.net/gh/$REPO@$BRANCH/release/version.json",
            "https://ghfast.top/https://raw.githubusercontent.com/$REPO/$BRANCH/release/version.json",
        )
        private val APK_URLS = listOf(
            "https://raw.githubusercontent.com/$REPO/$BRANCH/release/QuKaZhongJieZhe.apk",
            "https://cdn.jsdelivr.net/gh/$REPO@$BRANCH/release/QuKaZhongJieZhe.apk",
            "https://ghfast.top/https://raw.githubusercontent.com/$REPO/$BRANCH/release/QuKaZhongJieZhe.apk",
        )

        @Volatile
        private var instance: UpdateManager? = null

        fun get(context: Context): UpdateManager {
            return instance ?: synchronized(this) {
                instance ?: UpdateManager(context).also { instance = it }
            }
        }
    }
}
