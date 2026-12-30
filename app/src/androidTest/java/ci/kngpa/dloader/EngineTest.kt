package ci.kngpa.dloader

import android.media.MediaMetadataRetriever
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import kotlin.concurrent.thread

@RunWith(AndroidJUnit4::class)
class EngineTest {
    private val c = InstrumentationRegistry.getInstrumentation().targetContext
    private fun log(s: String) = Log.i("ESSAI", s)

    private fun describe(f: File): String {
        val m = MediaMetadataRetriever()
        m.setDataSource(f.absolutePath)
        fun k(i: Int) = m.extractMetadata(i)
        return "${f.name} ${f.length() / 1024} Ko ${k(MediaMetadataRetriever.METADATA_KEY_DURATION)} ms " +
            "h=${k(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)} audio=${k(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)}"
    }

    private fun get(url: String, q: Quality, live: Boolean = false, stopAfter: Long = 0): File = runBlocking {
        val i = Engine.info(c, url)
        log("info: ${i.title} | ${i.author} | ${i.duration}s | ${i.liveStatus} | ${i.maxHeight}p")
        val j = Job(UUID.randomUUID().toString(), i.url, i.title, i.thumb, q, live || i.isLive)
        if (stopAfter > 0) thread { Thread.sleep(stopAfter); log("arrêt demandé"); Engine.stop(j) }
        Engine.download(c, j) { _, l -> if (l.isNotBlank()) Log.d("ESSAI", l) }.also { log("OK $q: " + describe(it)) }
    }

    @Test fun a_moteur() = runBlocking { log("moteur " + Engine.prepare(c)); Unit }

    @Test fun b_imageEtSonSepares() {
        val f = get("https://devstreaming-cdn.apple.com/videos/streaming/examples/img_bipbop_adv_example_ts/master.m3u8", Quality.HD)
        assertTrue(f.extension == "mp4" && describe(f).contains("audio=yes"))
    }

    @Test fun c_mp3() {
        assertTrue(get("https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8", Quality.MP3).extension == "mp3")
    }

    @Test fun d_directArrete() {
        repeat(6) { n -> // plusieurs fois : l'arrêt dépend du moment exact
            val f = get("https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8", Quality.MAX, live = true, stopAfter = 7000L + n * 700)
            assertTrue(f.extension == "mp4" && describe(f).contains("audio=yes"))
        }
    }

    /** Sites réels : informatif, car ils bloquent souvent les serveurs de GitHub. */
    @Test fun e_sitesReels() {
        for ((u, stop) in listOf(
            "https://www.youtube.com/watch?v=jNQXAC9IVRw" to 0L,
            "https://www.youtube.com/watch?v=aqz-KE-bpKQ" to 0L,
            "https://www.facebook.com/facebook/videos/10153231379946729/" to 0L,
        )) try { get(u, Quality.SD, stopAfter = stop) } catch (e: Throwable) {
            log("ECHEC $u => ${Engine.explain(e)} || ${e.message?.take(600)}")
        }
    }
}
