package cn.lockscreen.hurry.data

import android.content.ContentResolver
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaPlayer
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** 已复制并校验的私有铃声；调用方成功保存设置后再清理旧文件。 */
data class ImportedAlarmSound(val path: String, val displayName: String, val durationMillis: Long)

/** 提供可直接展示的导入失败原因，原铃声设置由调用方保持不变。 */
class AlarmSoundImportException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** 将系统文件选择器授予的音频复制到私有目录，避免依赖原文件和长期 URI 权限。 */
class AlarmSoundImporter(context: Context) {
    private val appContext = context.applicationContext

    /** 只返回完整可播放的新文件；失败或取消时清理本次产物，不修改已有铃声。 */
    suspend fun importSound(uri: Uri): ImportedAlarmSound {
        var publishedFile: File? = null
        try {
            return withContext(Dispatchers.IO) {
                if (uri.scheme != ContentResolver.SCHEME_CONTENT) {
                    throw AlarmSoundImportException("请通过系统文件选择器选择音频")
                }
                currentCoroutineContext().ensureActive()
                val displayName = readDisplayNameAndCheckSize(uri)
                val directory = File(appContext.filesDir, DIRECTORY)
                if (!directory.isDirectory && !directory.mkdirs()) {
                    throw AlarmSoundImportException("无法创建铃声目录，请检查手机存储空间")
                }
                val id = UUID.randomUUID().toString()
                val temporary = File(directory, "$id.tmp")
                val destination = File(directory, "$id.audio")
                try {
                    copyDocument(uri, temporary)
                    currentCoroutineContext().ensureActive()
                    val durationMillis = validateAudio(temporary)
                    currentCoroutineContext().ensureActive()
                    // 同目录原子发布新文件；旧文件在设置成功提交前始终保留。
                    Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
                    publishedFile = destination
                    currentCoroutineContext().ensureActive()
                    ImportedAlarmSound(destination.absolutePath, displayName, durationMillis)
                } finally {
                    temporary.delete()
                }
            }
        } catch (error: Exception) {
            // withContext 返回主线程前也可能取消，因此在外层清理已发布但未交付的文件。
            withContext(NonCancellable + Dispatchers.IO) { publishedFile?.delete() }
            when (error) {
                is CancellationException -> throw error
                is AlarmSoundImportException -> throw error
                else -> throw AlarmSoundImportException("无法读取或解码所选音频，原铃声未更改", error)
            }
        }
    }

    /** 设置提交失败时丢弃新文件，或提交成功后移除旧文件；拒绝受控目录外路径。 */
    suspend fun discard(path: String?): Boolean = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        resolveFile(appContext, path)?.delete() ?: false
    }

    private fun readDisplayNameAndCheckSize(uri: Uri): String {
        var name: String? = null
        appContext.contentResolver.query(
            uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (sizeIndex >= 0 && !cursor.isNull(sizeIndex) && cursor.getLong(sizeIndex) > MAX_BYTES) {
                    throw AlarmSoundImportException("音频不能超过 30 MB")
                }
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex >= 0 && !cursor.isNull(nameIndex)) name = cursor.getString(nameIndex)
            }
        }
        return name?.replace(Regex("[\\p{Cntrl}\\p{Cf}]"), "")?.trim()?.take(100)
            ?.takeIf(String::isNotBlank) ?: "自选铃声"
    }

    /** 实际读取字节数也受限，不能相信提供方报告的大小。 */
    private suspend fun copyDocument(uri: Uri, destination: File) {
        val input = appContext.contentResolver.openInputStream(uri)
            ?: throw AlarmSoundImportException("无法打开所选音频")
        input.use { source ->
            FileOutputStream(destination).use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var total = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = source.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > MAX_BYTES) throw AlarmSoundImportException("音频不能超过 30 MB")
                    output.write(buffer, 0, read)
                }
                if (total == 0L) throw AlarmSoundImportException("所选音频是空文件")
                currentCoroutineContext().ensureActive()
                output.fd.sync()
            }
        }
    }

    /** 同时检查音轨和播放器准备结果，不以扩展名或 MIME 声明作为可播放证据。 */
    private fun validateAudio(file: File): Long {
        val extractor = MediaExtractor()
        try {
            FileInputStream(file).use { extractor.setDataSource(it.fd) }
            val hasAudio = (0 until extractor.trackCount).any { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            }
            if (!hasAudio) throw AlarmSoundImportException("所选文件没有音频轨道")
        } finally {
            extractor.release()
        }
        val probe = MediaPlayer()
        try {
            FileInputStream(file).use { probe.setDataSource(it.fd) }
            probe.prepare()
            val duration = probe.duration.toLong()
            if (duration <= 0) throw AlarmSoundImportException("所选音频没有有效时长")
            return duration
        } finally {
            probe.release()
        }
    }

    companion object {
        const val MAX_BYTES = 30L * 1024 * 1024
        private const val DIRECTORY = "alarm_sounds"
        private val FILE_NAME = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.audio")

        /** 播放和清理共用同一边界，拒绝任意文件、目录穿越和指向目录外的软链接。 */
        internal fun resolveFile(context: Context, path: String?): File? {
            if (path.isNullOrBlank()) return null
            return try {
                val directory = File(context.applicationContext.filesDir, DIRECTORY).canonicalFile
                val candidate = File(path)
                if (!candidate.isAbsolute || !FILE_NAME.matches(candidate.name)) return null
                if (candidate.parentFile?.canonicalFile != directory) return null
                val canonical = candidate.canonicalFile
                canonical.takeIf { it.parentFile == directory && it.name == candidate.name && it.isFile }
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null
            }
        }
    }
}
