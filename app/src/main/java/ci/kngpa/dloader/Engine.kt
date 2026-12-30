package ci.kngpa.dloader

import android.content.Context
import android.media.MediaScannerConnection
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/** Pilote yt-dlp et ffmpeg, embarqués dans l'app. */
object Engine {
    private const val DAY = 24 * 3600 * 1000L
    private val mutex = Mutex()
    private var ready = false

    /** Prépare le moteur et le met à jour une fois par jour : YouTube et Facebook changent souvent. */
    suspend fun prepare(c: Context, force: Boolean = false): String = withContext(Dispatchers.IO) {
        mutex.withLock {
            val app = c.applicationContext
            if (!ready) {
                YoutubeDL.getInstance().init(app)
                FFmpeg.getInstance().init(app)
                ready = true
            }
            if (force || System.currentTimeMillis() - Store.lastUpdate(app) > DAY) {
                try {
                    YoutubeDL.getInstance().updateYoutubeDL(app, YoutubeDL.UpdateChannel.STABLE)
                    Store.setLastUpdate(app, System.currentTimeMillis())
                } catch (e: Exception) {
                    if (force) throw e // sinon on continue avec la version présente
                }
            }
            YoutubeDL.getInstance().version(app) ?: ""
        }
    }

    suspend fun info(c: Context, url: String): Info = withContext(Dispatchers.IO) {
        prepare(c)
        val r = YoutubeDLRequest(url)
        r.addOption("--dump-single-json")
        r.addOption("--no-playlist")
        r.addOption("--playlist-items", "1")
        r.addOption("--no-warnings")
        r.addOption("--socket-timeout", "30")
        val out = YoutubeDL.getInstance().execute(r).out
        var o = JSONObject(out.substring(out.indexOf('{')))
        o.optJSONArray("entries")?.optJSONObject(0)?.let { o = it }
        var height = 0
        o.optJSONArray("formats")?.let { f ->
            for (i in 0 until f.length()) height = maxOf(height, f.getJSONObject(i).optInt("height", 0))
        }
        fun s(k: String) = if (o.isNull(k)) "" else o.optString(k)
        val status = s("live_status").ifEmpty {
            if (o.optBoolean("is_live")) "is_live" else if (o.optBoolean("was_live")) "was_live" else ""
        }
        Info(
            s("webpage_url").ifEmpty { url }, s("title").ifEmpty { "Vidéo" },
            s("uploader").ifEmpty { s("channel") }, s("thumbnail"),
            o.optDouble("duration", 0.0).let { if (it.isNaN()) 0L else it.toLong() }, status, height
        )
    }

    /** Bloquant. Renvoie le fichier final. */
    fun download(c: Context, job: Job, onProgress: (Float, String) -> Unit): File {
        if (job.stopRequested) throw Exception("En pause")
        job.dir.mkdirs()
        val r = YoutubeDLRequest(job.url)
        r.addOption("--no-playlist")
        r.addOption("--playlist-items", "1")
        r.addOption("--no-mtime")
        r.addOption("--continue")
        r.addOption("--windows-filenames")
        r.addOption("--retries", "20")
        r.addOption("--fragment-retries", "20")
        r.addOption("--socket-timeout", "30")
        r.addOption("--concurrent-fragments", "4")
        r.addOption("-o", job.dir.absolutePath + "/%(title).120B.%(ext)s")
        job.quality.options(job.live).forEach { (k, v) ->
            if (v == null) r.addOption(k) else r.addOption(k, v)
        }
        try {
            YoutubeDL.getInstance().execute(r, job.id) { p, _, line -> onProgress(p, line) }
        } catch (e: Exception) {
            // Direct arrêté par l'utilisateur : on garde ce qui a été enregistré.
            if (!(job.live && job.stopRequested) || job.deleted) throw e
        }
        val done = media(job.dir).filter { !it.name.endsWith(".part") }
        val result = if (job.live && job.stopRequested && media(job.dir).any { it.name.endsWith(".part") })
            remux(c, job)
        else done.maxByOrNull { it.length() } ?: throw Exception("Aucun fichier vidéo reçu")
        return publish(c, job, result)
    }

    private fun media(dir: File) = dir.listFiles().orEmpty()
        .filter { it.isFile && it.length() > 0 && !it.name.endsWith(".ytdl") }

    /** Transforme l'enregistrement brut d'un direct arrêté en vrai MP4/MP3 lisible. */
    private fun remux(c: Context, job: Job): File {
        val parts = media(job.dir).filter { it.name.endsWith(".part") }
            .sortedByDescending { it.length() }.take(2)
        val audio = job.quality == Quality.MP3
        val ext = if (audio) "mp3" else "mp4"
        val out = File(job.dir, "final.$ext")
        val lib = File(c.applicationInfo.nativeLibraryDir)
        val packs = File(c.noBackupFilesDir, "youtubedl-android/packages")
        val cmd = mutableListOf(File(lib, "libffmpeg.so").absolutePath, "-y", "-nostdin", "-loglevel", "error")
        parts.forEach { cmd += listOf("-i", it.absolutePath) }
        if (audio) cmd += listOf("-vn", "-q:a", "0")
        else {
            parts.indices.forEach { cmd += listOf("-map", "$it:v?", "-map", "$it:a?") }
            cmd += listOf("-c", "copy", "-movflags", "+faststart")
        }
        cmd += out.absolutePath
        val pb = ProcessBuilder(cmd).redirectErrorStream(true)
        pb.environment()["LD_LIBRARY_PATH"] =
            listOf("python", "ffmpeg").joinToString(":") { File(packs, "$it/usr/lib").absolutePath }
        val code = try {
            val p = pb.start()
            p.inputStream.readBytes()
            p.waitFor()
        } catch (e: Exception) { -1 }
        if (code == 0 && out.length() > 0) return out
        out.delete()
        // Secours : le flux brut reste lisible par VLC et les logiciels de montage.
        return File(job.dir, "final.ts").also { parts.first().renameTo(it) }
    }

    private fun publish(c: Context, job: Job, src: File): File {
        val base = (if (src.name.startsWith("final.")) job.title else src.nameWithoutExtension)
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ").trim().take(80).ifEmpty { "Video" }
        var dest = File(Store.folder, "$base.${src.extension}")
        var n = 2
        while (dest.exists()) dest = File(Store.folder, "$base (${n++}).${src.extension}")
        if (!src.renameTo(dest)) { src.copyTo(dest); src.delete() }
        job.dir.deleteRecursively()
        MediaScannerConnection.scanFile(c, arrayOf(dest.absolutePath), null, null)
        return dest
    }

    /** Arrête un téléchargement ; ffmpeg reçoit d'abord SIGINT pour fermer son fichier correctement. */
    fun stop(job: Job) {
        job.stopRequested = true
        val self = android.os.Process.myPid()
        fun pids() = File("/proc").listFiles().orEmpty().mapNotNull { d ->
            val pid = d.name.toIntOrNull() ?: return@mapNotNull null
            if (pid == self) return@mapNotNull null
            val cmd = try { File(d, "cmdline").readText() } catch (e: Exception) { "" }
            if (cmd.contains(job.dir.absolutePath)) pid to cmd else null
        }
        // Liste figée avant l'arrêt : ne jamais toucher au ffmpeg que remux() lance juste après.
        val before = pids()
        val ff = before.filter { it.second.substringBefore('\u0000').contains("ffmpeg") }
        ff.forEach { android.os.Process.sendSignal(it.first, 2) }
        if (ff.isNotEmpty()) Thread.sleep(1500)
        YoutubeDL.getInstance().destroyProcessById(job.id)
        val old = before.map { it.first }.toSet()
        pids().filter { it.first in old }.forEach { android.os.Process.killProcess(it.first) }
    }

    fun explain(e: Throwable): String {
        val m = e.message.orEmpty()
        fun has(vararg k: String) = k.any { m.contains(it, true) }
        return when {
            has("No space left", "ENOSPC") -> "Plus assez d'espace sur le téléphone."
            has("not a bot") -> "YouTube bloque ta connexion pour le moment. Change de réseau (Wi-Fi ou données mobiles) et réessaie."
            has("private", "login", "log in", "sign in", "cookies", "registered users") ->
                "Vidéo privée ou réservée aux personnes connectées : elle ne peut pas être récupérée."
            has("will begin", "Premieres in", "live event has ended") -> "Ce direct n'est pas disponible pour l'instant (pas commencé, ou rediffusion en préparation)."
            has("DRM") -> "Vidéo protégée : téléchargement impossible."
            has("Unsupported URL", "is not a valid URL") -> "Ce lien n'est pas celui d'une vidéo. Ouvre la vidéo, puis Partager > Copier le lien."
            has("resolve", "timed out", "Network is unreachable", "Connection") -> "Problème de connexion Internet. Réessaie."
            has("unavailable", "removed", "not available") -> "Cette vidéo n'est plus disponible."
            else -> "Échec : " + (m.lines().lastOrNull { it.contains("ERROR") } ?: m).removePrefix("ERROR: ").take(220)
        }
    }
}
