package ci.kngpa.dloader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Garde les téléchargements actifs écran éteint ou app fermée. */
class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val slots = Semaphore(3)
    private var active = 0 // modifié uniquement sur le fil principal
    private var lastNotif = 0L
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("dl", "Téléchargements en cours", NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel("fin", "Téléchargements terminés", NotificationManager.IMPORTANCE_DEFAULT))
        }
        wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "dloader:dl").also { it.acquire() }
    }

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        ServiceCompat.startForeground(
            this, 1, notif("Préparation…", -1f),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        )
        val job = Store.jobs.find { it.id == i?.getStringExtra("id") }
        if (job == null) {
            if (active == 0) stopSelf()
            return START_NOT_STICKY
        }
        active++
        scope.launch {
            slots.withPermit { process(job) }
            Store.ui { if (--active == 0) stopSelf() }
        }
        return START_NOT_STICKY
    }

    private suspend fun process(job: Job) {
        if (job.deleted) return
        Store.ui { job.status = Status.RUNNING; job.detail = "Préparation…" }
        try {
            Engine.prepare(this)
            if (job.deleted) return
            val f = Engine.download(this, job) { p, line -> onProgress(job, p, line) }
            Store.ui { job.file = f.absolutePath; job.detail = ""; job.status = Status.DONE }
            done(job, "Téléchargement terminé")
        } catch (e: Throwable) {
            if (!job.deleted) {
                Store.ui {
                    job.detail = if (job.stopRequested) "En pause." else Engine.explain(e)
                    job.status = Status.FAILED
                }
                if (!job.stopRequested) done(job, "Téléchargement échoué")
            }
        } finally {
            if (job.deleted) job.dir.deleteRecursively()
        }
        Store.save(this)
    }

    private fun onProgress(job: Job, p: Float, line: String) {
        val now = System.currentTimeMillis()
        if (now - lastNotif < 500) return
        lastNotif = now
        val detail = when {
            job.live -> "Enregistrement du direct · " + size(job.dir.listFiles().orEmpty().sumOf { it.length() })
            line.contains("Merger") || line.contains("Remuxer") || line.contains("ExtractAudio") -> "Assemblage image et son…"
            else -> {
                val of = Regex("of\\s+~?\\s*([\\d.]+\\w+)").find(line)?.groupValues?.get(1)
                val at = Regex("at\\s+([\\d.]+\\w+/s)").find(line)?.groupValues?.get(1)
                val eta = Regex("ETA\\s+([\\d:]+)").find(line)?.groupValues?.get(1)
                listOfNotNull(of, at, eta?.let { "reste $it" }).joinToString(" · ")
                    .replace("iB", "o").ifEmpty { null }
            }
        }
        Store.ui {
            if (job.status == Status.RUNNING) {
                if (detail != null) job.detail = detail
                if (!job.live && p in 0f..100f) job.progress = p
            }
        }
        getSystemService(NotificationManager::class.java)
            .notify(1, notif(job.title, if (job.live) -1f else p))
    }

    private fun open(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
    )

    private fun notif(text: String, p: Float): Notification =
        NotificationCompat.Builder(this, "dl").setSmallIcon(R.drawable.ic_notif)
            .setContentTitle("Dloader RS télécharge").setContentText(text)
            .setProgress(100, p.coerceAtLeast(0f).toInt(), p < 0)
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open()).build()

    private fun done(job: Job, title: String) =
        getSystemService(NotificationManager::class.java).notify(
            job.id.hashCode(),
            NotificationCompat.Builder(this, "fin").setSmallIcon(R.drawable.ic_notif)
                .setContentTitle(title).setContentText(job.title)
                .setAutoCancel(true).setContentIntent(open()).build()
        )

    override fun onDestroy() {
        scope.cancel()
        wake?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    companion object {
        fun start(c: Context, job: Job) {
            job.stopRequested = false
            job.status = Status.WAITING
            job.progress = -1f
            job.detail = "En attente…"
            Store.save(c)
            ContextCompat.startForegroundService(
                c, Intent(c, DownloadService::class.java).putExtra("id", job.id)
            )
        }

        fun size(b: Long) = when {
            b >= 1L shl 30 -> "%.2f Go".format(b / 1073741824.0)
            else -> "%.0f Mo".format(b / 1048576.0)
        }
    }
}
