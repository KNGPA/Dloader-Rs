package ci.kngpa.dloader

import android.content.Context
import android.os.Environment
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class Quality(val label: String, val detail: String) {
    MAX("Meilleure qualité", "Jusqu'à 4K si disponible"),
    FHD("1080p", "H.264, idéal pour le montage"),
    HD("720p", "Bon compromis"),
    SD("480p", "Fichier léger"),
    MP3("Audio seul", "MP3");

    /** Options yt-dlp. `live` : un seul flux, pour pouvoir arrêter proprement à tout moment. */
    fun options(live: Boolean): List<Pair<String, String?>> {
        if (this == MP3) return listOf(
            "-f" to "ba/b", "-x" to null, "--audio-format" to "mp3", "--audio-quality" to "0"
        )
        val sort = when (this) {
            MAX -> "res,fps,acodec:aac"
            FHD -> "res:1080,vcodec:h264,fps,acodec:aac"
            HD -> "res:720,vcodec:h264,fps,acodec:aac"
            else -> "res:480,vcodec:h264,acodec:aac"
        }
        return listOf(
            "-f" to if (live) "b/bv*+ba" else "bv*+ba/b",
            "-S" to sort,
            "--merge-output-format" to "mp4",
            "--remux-video" to "mp4"
        )
    }
}

enum class Status { WAITING, RUNNING, FINISHING, DONE, FAILED }

data class Info(
    val url: String, val title: String, val author: String, val thumb: String,
    val duration: Long, val liveStatus: String, val maxHeight: Int
) {
    val isLive get() = liveStatus == "is_live"
}

class Job(
    val id: String, val url: String, val title: String, val thumb: String,
    val quality: Quality, val live: Boolean
) {
    var status by mutableStateOf(Status.WAITING)
    var progress by mutableStateOf(-1f)
    var detail by mutableStateOf("")
    var file by mutableStateOf("")
    @Volatile var stopRequested = false
    @Volatile var deleted = false

    val dir get() = File(Store.folder, ".tmp/$id")
}

/** Liste des téléchargements, conservée entre deux ouvertures de l'app. */
object Store {
    val jobs = mutableStateListOf<Job>()
    private val main = Handler(Looper.getMainLooper())

    @Suppress("DEPRECATION")
    val folder: File
        get() = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Dloader RS"
        )

    fun ui(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    private fun prefs(c: Context) = c.getSharedPreferences("dloader", Context.MODE_PRIVATE)

    fun load(c: Context) {
        val arr = JSONArray(prefs(c).getString("jobs", "[]"))
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val q = Quality.entries.find { it.name == o.getString("q") } ?: continue
            jobs += Job(
                o.getString("id"), o.getString("url"), o.getString("title"),
                o.getString("thumb"), q, o.getBoolean("live")
            ).apply {
                file = o.getString("file")
                if (o.getBoolean("done")) status = Status.DONE
                else {
                    status = Status.FAILED
                    detail = o.optString("detail").ifEmpty { "Interrompu. Touche Réessayer pour reprendre." }
                }
            }
        }
    }

    fun save(c: Context) = ui {
        val arr = JSONArray()
        jobs.forEach { j ->
            arr.put(
                JSONObject().put("id", j.id).put("url", j.url).put("title", j.title)
                    .put("thumb", j.thumb).put("q", j.quality.name).put("live", j.live)
                    .put("file", j.file).put("done", j.status == Status.DONE)
                    .put("detail", if (j.status == Status.FAILED) j.detail else "")
            )
        }
        prefs(c).edit().putString("jobs", arr.toString()).apply()
    }

    fun lastUpdate(c: Context) = prefs(c).getLong("maj", 0)
    fun setLastUpdate(c: Context, t: Long) = prefs(c).edit().putLong("maj", t).apply()
}
