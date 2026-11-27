package io.legado.app.help.storage

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import io.legado.app.constant.AppLog
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.AppWebDav
import io.legado.app.help.DirectLinkUpload
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.help.config.ThemeConfig
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.model.BookCover
import io.legado.app.utils.FileUtils
import io.legado.app.utils.CompletedFile
import io.legado.app.utils.GSON
import io.legado.app.utils.LogUtils
import io.legado.app.utils.compress.ZipUtils
import io.legado.app.utils.createFolderIfNotExist
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.utils.externalFiles
import io.legado.app.utils.getFile
import io.legado.app.utils.isContentScheme
import io.legado.app.utils.normalizeFileName
import io.legado.app.utils.openOutputStream
import io.legado.app.utils.outputStream
import io.legado.app.utils.writeToOutputStream
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import splitties.init.appCtx
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import io.legado.app.model.VideoPlay.VIDEO_PREF_NAME
import me.ag2s.epublib.util.zip.AndroidZipFile

/**
 * 备份
 */
object Backup {

    val backupPath: String by lazy {
        appCtx.filesDir.getFile("backup").createFolderIfNotExist().absolutePath
    }
    val zipFilePath = "${appCtx.externalFiles.absolutePath}${File.separator}tmp_backup.zip"

    private const val TAG = "Backup"

    internal val workspaceMutex = Mutex()

    private val backupFileNames by lazy {
        arrayOf(
            "bookshelf.json",
            "bookmark.json",
            "bookGroup.json",
            "bookSource.json",
            "rssSources.json",
            "rssStar.json",
            "replaceRule.json",
            "readRecord.json",
            "searchHistory.json",
            "sourceSub.json",
            "txtTocRule.json",
            "httpTTS.json",
            "keyboardAssists.json",
            "dictRule.json",
            "servers.json",
            DirectLinkUpload.ruleFileName,
            ReadBookConfig.configFileName,
            ReadBookConfig.shareConfigFileName,
            ThemeConfig.configFileName,
            BookCover.configFileName,
            "config.xml",
            "videoConfig.xml"
        )
    }

    private fun getNowZipFileName(): String {
        val backupDate = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss-SSS", Locale.US)
            .format(Date(System.currentTimeMillis()))
        val deviceName = AppConfig.webDavDeviceName
        return if (deviceName?.isNotBlank() == true) {
            "backup${backupDate}-${deviceName}.zip"
        } else {
            "backup${backupDate}.zip"
        }.normalizeFileName()
    }

    private fun shouldBackup(): Boolean {
        val lastBackup = LocalConfig.lastBackup
        return lastBackup + TimeUnit.DAYS.toMillis(1) < System.currentTimeMillis()
    }

    fun autoBack(context: Context) {
        if (shouldBackup()) {
            Coroutine.async {
                workspaceMutex.withLock {
                    if (shouldBackup()) {
                        backup(context, AppConfig.backupPath)
                    }
                }
            }.onError {
                AppLog.put("自动备份失败\n${it.localizedMessage}")
            }
        }
    }

    suspend fun backupLocked(context: Context, path: String?): Exception? =
        workspaceMutex.withLock {
            withContext(IO) {
                backup(context, path)
            }
        }

    private suspend fun backup(context: Context, path: String?): Exception? {
        LogUtils.d(TAG, "开始备份 path:$path")
        val aes = BackupAES()
        FileUtils.delete(backupPath)
        writeListToJson(appDb.bookDao.all, "bookshelf.json", backupPath)
        writeListToJson(appDb.bookmarkDao.all, "bookmark.json", backupPath)
        writeListToJson(appDb.bookGroupDao.all, "bookGroup.json", backupPath)
        writeListToJson(appDb.bookSourceDao.all, "bookSource.json", backupPath)
        writeListToJson(appDb.rssSourceDao.all, "rssSources.json", backupPath)
        writeListToJson(appDb.rssStarDao.all, "rssStar.json", backupPath)
        writeListToJson(appDb.replaceRuleDao.all, "replaceRule.json", backupPath)
        writeListToJson(appDb.readRecordDao.all, "readRecord.json", backupPath)
        writeListToJson(appDb.searchKeywordDao.all, "searchHistory.json", backupPath)
        writeListToJson(appDb.ruleSubDao.all, "sourceSub.json", backupPath)
        writeListToJson(appDb.txtTocRuleDao.all, "txtTocRule.json", backupPath)
        writeListToJson(appDb.httpTTSDao.all, "httpTTS.json", backupPath)
        writeListToJson(appDb.keyboardAssistsDao.all, "keyboardAssists.json", backupPath)
        writeListToJson(appDb.dictRuleDao.all, "dictRule.json", backupPath)
        GSON.toJson(appDb.serverDao.all).let { json ->
            aes.runCatching {
                encryptBase64(json)
            }.getOrDefault(json).let {
                FileUtils.createFileIfNotExist(backupPath + File.separator + "servers.json")
                    .writeText(it)
            }
        }
        currentCoroutineContext().ensureActive()
        GSON.toJson(ReadBookConfig.configList).let {
            FileUtils.createFileIfNotExist(backupPath + File.separator + ReadBookConfig.configFileName)
                .writeText(it)
        }
        GSON.toJson(ReadBookConfig.shareConfig).let {
            FileUtils.createFileIfNotExist(backupPath + File.separator + ReadBookConfig.shareConfigFileName)
                .writeText(it)
        }
        GSON.toJson(ThemeConfig.configList).let {
            FileUtils.createFileIfNotExist(backupPath + File.separator + ThemeConfig.configFileName)
                .writeText(it)
        }
        DirectLinkUpload.getConfig()?.let {
            FileUtils.createFileIfNotExist(backupPath + File.separator + DirectLinkUpload.ruleFileName)
                .writeText(GSON.toJson(it))
        }
        BookCover.getConfig()?.let {
            FileUtils.createFileIfNotExist(backupPath + File.separator + BookCover.configFileName)
                .writeText(GSON.toJson(it))
        }
        currentCoroutineContext().ensureActive()
        val preferences = appCtx.defaultSharedPreferences.all
            .filterKeys(BackupConfig::keyIsNotIgnore)
            .mapValues { (key, value) ->
                if (key == PreferKey.webDavPassword) {
                    aes.runCatching { encryptBase64(value.toString()) }.getOrDefault(value.toString())
                } else value
            }
        BackupPreferences.write(File(backupPath, "config.xml"), preferences)
        currentCoroutineContext().ensureActive()
        BackupPreferences.write(
            File(backupPath, "videoConfig.xml"),
            appCtx.getSharedPreferences(VIDEO_PREF_NAME, Context.MODE_PRIVATE).all
        )
        currentCoroutineContext().ensureActive()
        val zipFileName = getNowZipFileName()
        val paths = arrayListOf(*backupFileNames)
        for (i in 0 until paths.size) {
            paths[i] = backupPath + File.separator + paths[i]
        }
        FileUtils.delete(zipFilePath)
        val keepCount = AppConfig.backupKeepCount
        val cloudError = try {
            if (!ZipUtils.zipFiles(paths, zipFilePath)) {
                throw NoStackTraceException("创建备份压缩包失败")
            }
            when {
                path.isNullOrBlank() -> {
                    copyBackup(context.externalFiles, zipFileName, keepCount)
                }

                path.isContentScheme() -> {
                    copyBackup(context, path.toUri(), zipFileName, keepCount)
                }

                else -> {
                    copyBackup(File(path), zipFileName, keepCount)
                }
            }
            LocalConfig.lastBackup = System.currentTimeMillis()
            try {
                AppWebDav.backUpWebDav(zipFileName, keepCount)
                null
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                AppLog.put("上传备份至webdav失败\n$e", e)
                e
            }
        } finally {
            FileUtils.delete(backupPath)
            FileUtils.delete(zipFilePath)
        }
        currentCoroutineContext().ensureActive()
        if (cloudError == null) {
            try {
                val backgrounds = ReadBookConfig.getAllPicBgStr().map {
                    if (it.contains(File.separator)) File(it) else appCtx.externalFiles.getFile("bg", it)
                }
                AppWebDav.upBgs(backgrounds)
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                AppLog.put("同步 WebDAV 阅读背景失败\n${e.localizedMessage}", e)
            }
        }
        return cloudError
    }

    private suspend fun writeListToJson(list: List<Any>, fileName: String, path: String) {
        currentCoroutineContext().ensureActive()
        withContext(IO) {
            if (list.isNotEmpty()) {
                LogUtils.d(TAG, "阅读备份 $fileName 列表大小 ${list.size}")
                val file = FileUtils.createFileIfNotExist(path + File.separator + fileName)
                file.outputStream().buffered().use {
                    GSON.writeToOutputStream(it, list)
                }
                LogUtils.d(TAG, "阅读备份 $fileName 写入大小 ${file.length()}")
            } else {
                LogUtils.d(TAG, "阅读备份 $fileName 列表为空")
            }
        }
    }

    @Throws(Exception::class)
    @Suppress("SameParameterValue")
    private fun copyBackup(context: Context, uri: Uri, fileName: String, keepCount: Int) {
        val treeDoc = DocumentFile.fromTreeUri(context, uri)!!
        treeDoc.findFile(fileName)?.delete()
        val fileDoc = treeDoc.createFile("", fileName)
            ?: throw NoStackTraceException("创建文件失败")
        val outputS = fileDoc.openOutputStream()
        try {
            (outputS ?: throw NoStackTraceException("打开OutputStream失败")).use {
                FileInputStream(zipFilePath).use { inputS ->
                    inputS.copyTo(it)
                }
            }
        } catch (e: Exception) {
            // A failed document-provider write must not masquerade as a good snapshot.
            runCatching { fileDoc.delete() }
            throw e
        }
        cleanupLocalBackups(treeDoc, fileName, keepCount)
    }

    @Throws(Exception::class)
    @Suppress("SameParameterValue")
    private fun copyBackup(rootFile: File, fileName: String, keepCount: Int) {
        FileInputStream(File(zipFilePath)).use { inputS ->
            CompletedFile.write(File(rootFile, fileName)) { inputS.copyTo(it) }
        }
        runCatching {
            if (keepCount > 0) {
                val files = rootFile.listFiles()?.filter { it.isFile && it.length() > 0L }.orEmpty()
                BackupRetention.obsolete(files, keepCount, fileName,
                    AppConfig.webDavDeviceName?.normalizeFileName(), includeLegacyLocal = true,
                    isComplete = { BackupRetention.isCompleteArchive(it) }) { it.name }
                    .forEach { file ->
                        if (!file.delete()) AppLog.put("清理本地旧备份失败: ${file.name}")
                    }
            }
        }.onFailure { AppLog.put("清理本地旧备份失败", it) }
    }

    private fun cleanupLocalBackups(root: DocumentFile, currentName: String, keepCount: Int) {
        runCatching {
            if (keepCount > 0) {
                val files = root.listFiles().filter { it.isFile && it.length() > 0L }
                BackupRetention.obsolete(files, keepCount, currentName,
                    AppConfig.webDavDeviceName?.normalizeFileName(), includeLegacyLocal = true,
                    isComplete = { isCompleteDocumentBackup(it) }) { it.name.orEmpty() }
                    .forEach { file ->
                        if (!file.delete()) AppLog.put("清理本地旧备份失败: ${file.name}")
                    }
            }
        }.onFailure { AppLog.put("清理本地旧备份失败", it) }
    }

    suspend fun clearCache() = workspaceMutex.withLock {
        FileUtils.delete(backupPath)
        FileUtils.delete(zipFilePath)
    }

    private fun isCompleteDocumentBackup(file: DocumentFile): Boolean = runCatching {
        val descriptor = appCtx.contentResolver.openFileDescriptor(file.uri, "r") ?: return false
        val zip = AndroidZipFile(descriptor, file.name.orEmpty())
        try {
            zip.entries()?.hasMoreElements() == true
        } finally {
            zip.close()
        }
    }.getOrDefault(false)
}
