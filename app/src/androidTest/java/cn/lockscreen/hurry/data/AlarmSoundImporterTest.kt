package cn.lockscreen.hurry.data

import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.media.MediaPlayer
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.lockscreen.hurry.MainActivity
import cn.lockscreen.hurry.guard.AlarmPlayer
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.PI
import kotlin.math.sin

/** 真实文件提供方与播放器集成；私有目录隔离，不读写应用的铃声设置或已有文件。 */
@RunWith(AndroidJUnit4::class)
class AlarmSoundImporterTest {
    private lateinit var context: Context
    private lateinit var directory: File
    private lateinit var importer: AlarmSoundImporter
    private val documents = mutableListOf<Uri>()

    @Before
    fun setUp() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        directory = File(target.cacheDir, "alarm-import-test-${UUID.randomUUID()}")
        assertTrue(directory.mkdirs())
        context = object : ContextWrapper(target) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = directory
        }
        importer = AlarmSoundImporter(context)
    }

    @After
    fun tearDown() {
        try {
            documents.forEach { context.contentResolver.delete(it, null, null) }
        } finally {
            // 仅删除本次测试创建的独立缓存根，不触及真实 filesDir。
            if (::directory.isInitialized) directory.deleteRecursively()
        }
    }

    @Test
    fun wavContentUriCopiesPrivatelyAndPlaysAfterSourceDeletion(): Unit = runBlocking {
        val bytes = wavBytes()
        val source = createDownload("valid.wav") { it.write(bytes) }
        val imported = importer.importSound(source)
        val copy = AlarmSoundImporter.resolveFile(context, imported.path)
        assertNotNull(copy)
        assertArrayEquals(bytes, requireNotNull(copy).readBytes())
        assertTrue(imported.durationMillis in 1_100L..1_300L)
        assertTrue(imported.displayName.endsWith("valid.wav"))
        assertEquals(1, context.contentResolver.delete(source, null, null))
        documents.remove(source)

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity {
                val alarm = AlarmPlayer(context)
                try {
                    assertTrue(alarm.startAlarm(imported.path))
                    val player = requireNotNull(currentPlayer(alarm))
                    assertEquals("应选中导入的曲目", imported.durationMillis, player.duration.toLong())
                    assertTrue("删除原文件后，警报仍应循环播放私有副本", player.isLooping && player.isPlaying)
                } finally {
                    alarm.stop()
                }
            }
        }
        assertTrue(importer.discard(imported.path))
        assertFalse(copy.exists())
    }

    @Test
    fun emptyAndInvalidDocumentsLeaveNoPublishedOrTemporaryFile(): Unit = runBlocking {
        val empty = createDownload("empty.wav") { }
        val invalid = createDownload("invalid.wav") { it.write("This is not audio".toByteArray()) }
        for (source in listOf(empty, invalid)) {
            expectImportFailure { importer.importSound(source) }
            assertTrue(File(directory, "alarm_sounds").listFiles().orEmpty().isEmpty())
        }
    }

    @Test
    fun documentLargerThanThirtyMiBIsRejectedBeforePublication(): Unit = runBlocking {
        val oversized = createDownload("oversized.wav") { output ->
            val chunk = ByteArray(1024 * 1024)
            repeat(30) { output.write(chunk) }
            output.write(0)
        }
        val error = expectImportFailure { importer.importSound(oversized) }
        assertTrue(error.message.orEmpty().contains("30 MB"))
        assertTrue(File(directory, "alarm_sounds").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun resolverRejectsOutsideRelativeAndTraversalPaths(): Unit = runBlocking {
        val sounds = File(directory, "alarm_sounds").apply { mkdirs() }
        val id = "${UUID.randomUUID()}.audio"
        val outside = File(directory, id).apply { writeBytes(wavBytes()) }
        val privateFile = File(sounds, "${UUID.randomUUID()}.audio").apply { writeBytes(wavBytes()) }
        assertNull(AlarmSoundImporter.resolveFile(context, outside.absolutePath))
        assertNull(AlarmSoundImporter.resolveFile(context, "alarm_sounds/${privateFile.name}"))
        assertNull(AlarmSoundImporter.resolveFile(context, File(sounds, "../$id").absolutePath))
        assertNull(AlarmSoundImporter.resolveFile(context, File(sounds, "arbitrary.wav").absolutePath))
        assertEquals(privateFile.canonicalFile, AlarmSoundImporter.resolveFile(context, privateFile.absolutePath))
        assertFalse(importer.discard(outside.absolutePath))
        assertTrue(outside.exists())
    }

    @Test
    fun missingAndInvalidCustomSoundsFallBackAndStopReleasesPlayback() {
        val sounds = File(directory, "alarm_sounds").apply { mkdirs() }
        val missing = File(sounds, "${UUID.randomUUID()}.audio")
        val invalid = File(sounds, "${UUID.randomUUID()}.audio").apply { writeText("invalid audio") }
        val outside = File(directory, "${UUID.randomUUID()}.audio").apply { writeBytes(wavBytes()) }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        ActivityScenario.launch(MainActivity::class.java).use {
            lateinit var alarm: AlarmPlayer
            instrumentation.runOnMainSync { alarm = AlarmPlayer(context) }
            try {
                for (path in listOf(missing.absolutePath, invalid.absolutePath, outside.absolutePath)) {
                    var started = false
                    var playing: MediaPlayer? = null
                    instrumentation.runOnMainSync {
                        started = alarm.startAlarm(path)
                        playing = currentPlayer(alarm)
                    }
                    assertTrue("失效的自选音频必须回退到内置铃声", started)
                    val nativePlayer = requireNotNull(playing)
                    assertTrue(nativePlayer.isPlaying)
                    instrumentation.runOnMainSync { alarm.stop() }
                    assertNull(currentPlayer(alarm))
                    var released = false
                    try { nativePlayer.isPlaying }
                    catch (_: IllegalStateException) { released = true }
                    assertTrue("stop 必须释放旧 MediaPlayer，而不仅是暂停", released)
                    instrumentation.runOnMainSync { alarm.stop() }
                }
            } finally {
                instrumentation.runOnMainSync { alarm.stop() }
            }
        }
    }

    /** 使用应用自己创建的 Downloads 项目获得 content URI，不申请额外存储权限。 */
    private fun createDownload(suffix: String, write: (OutputStream) -> Unit): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "hurry-test-${UUID.randomUUID()}-$suffix")
            put(MediaStore.Downloads.MIME_TYPE, "audio/wav")
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/LockScreenHurryTests")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
        documents += uri
        requireNotNull(resolver.openOutputStream(uri, "w")).use(write)
        resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        return uri
    }

    /** 生成短 PCM WAV 作为可解码音频证据，避免依赖外部测试资产或网络。 */
    private fun wavBytes(): ByteArray {
        val sampleRate = 16_000
        val samples = sampleRate * 12 / 10
        val dataSize = samples * 2
        return ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII)); putInt(36 + dataSize)
            put("WAVEfmt ".toByteArray(Charsets.US_ASCII)); putInt(16)
            putShort(1); putShort(1); putInt(sampleRate); putInt(sampleRate * 2)
            putShort(2); putShort(16)
            put("data".toByteArray(Charsets.US_ASCII)); putInt(dataSize)
            repeat(samples) { putShort((sin(it * 2 * PI * 660 / sampleRate) * 2_048).toInt().toShort()) }
        }.array()
    }

    /** 测试读取内部引用，仅用于确认原生资源已释放，不为生产代码新增可变测试入口。 */
    private fun currentPlayer(alarm: AlarmPlayer): MediaPlayer? =
        AlarmPlayer::class.java.getDeclaredField("player").apply { isAccessible = true }.get(alarm) as? MediaPlayer

    private suspend fun expectImportFailure(block: suspend () -> Unit): AlarmSoundImportException {
        try {
            block()
        } catch (error: AlarmSoundImportException) {
            return error
        }
        throw AssertionError("无效音频未被拒绝")
    }
}
