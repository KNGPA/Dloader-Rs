package ci.kngpa.dloader

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

class MainActivity : ComponentActivity() {
    private var shared by mutableStateOf("")
    private val ask = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (b == null) read(intent)
        if (Build.VERSION.SDK_INT >= 33) ask.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
        else if (Build.VERSION.SDK_INT <= 29) ask.launch(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE))
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFFFFB547), onPrimary = Color(0xFF2B1B00),
                    background = Color(0xFF101418), surface = Color(0xFF101418),
                    surfaceVariant = Color(0xFF1C2229), surfaceContainerHighest = Color(0xFF1C2229), onSurfaceVariant = Color(0xFFB4BEC9),
                    error = Color(0xFFFF8A80)
                )
            ) { Surface(Modifier.fillMaxSize()) { Home(shared) { shared = "" } } }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        read(intent)
    }

    private fun read(i: Intent?) {
        if (i?.action == Intent.ACTION_SEND) shared = link(i.getStringExtra(Intent.EXTRA_TEXT).orEmpty())
    }
}

fun link(t: String) = Regex("https?://\\S+").find(t)?.value.orEmpty()

private fun time(s: Long) =
    if (s >= 3600) "%d h %02d".format(s / 3600, s / 60 % 60) else "%d min %02d".format(s / 60, s % 60)

@Composable
fun Home(shared: String, consumed: () -> Unit) {
    val c = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var info by remember { mutableStateOf<Info?>(null) }
    var quality by remember { mutableStateOf(Quality.MAX) }
    var updating by remember { mutableStateOf(false) }

    fun analyse(u: String) {
        url = u; error = ""; info = null
        if (link(u).isEmpty()) { error = "Colle le lien d'une vidéo."; return }
        if (busy) return
        busy = true
        scope.launch {
            try { info = Engine.info(c, link(u)) } catch (e: Exception) { error = Engine.explain(e) }
            busy = false
        }
    }
    LaunchedEffect(shared) { if (shared.isNotEmpty()) { analyse(shared); consumed() } }

    LazyColumn(
        Modifier.fillMaxSize().safeDrawingPadding(),
        contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Dloader RS", fontSize = 28.sp, fontWeight = FontWeight.Bold)
                    Text("Vidéos et directs YouTube, Facebook", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(enabled = !updating, onClick = {
                    updating = true
                    scope.launch {
                        val msg = try { "Moteur à jour (" + Engine.prepare(c, true) + ")" }
                        catch (e: Exception) { "Mise à jour impossible. Vérifie ta connexion." }
                        Toast.makeText(c, msg, Toast.LENGTH_LONG).show()
                        updating = false
                    }
                }) { Text(if (updating) "Mise à jour…" else "Mettre à jour") }
            }
        }
        item {
            OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("Lien de la vidéo") })
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = !busy, modifier = Modifier.weight(1f), onClick = {
                    val cm = c.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    analyse(link(cm.primaryClip?.getItemAt(0)?.coerceToText(c)?.toString().orEmpty()))
                }) { Text("Coller") }
                Button(enabled = !busy, modifier = Modifier.weight(1f), onClick = { analyse(url) }) { Text("Chercher") }
            }
        }
        if (busy) item {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Recherche de la vidéo… (la première fois, l'app se prépare : patiente un peu)",
                Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (error.isNotEmpty()) item { Text(error, color = MaterialTheme.colorScheme.error) }
        info?.let { v ->
            item {
                Card {
                    if (v.thumb.isNotEmpty()) AsyncImage(v.thumb, null,
                        Modifier.fillMaxWidth().aspectRatio(16 / 9f), contentScale = ContentScale.Crop)
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(v.title, fontWeight = FontWeight.SemiBold, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        val kind = when (v.liveStatus) {
                            "is_live" -> "EN DIRECT"
                            "was_live", "post_live" -> "Rediffusion d'un direct"
                            else -> ""
                        }
                        Text(listOf(kind, v.author, if (v.duration > 0) time(v.duration) else "",
                            if (v.maxHeight > 0) "max ${v.maxHeight}p" else "")
                            .filter { it.isNotEmpty() }.joinToString(" · "),
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (v.isLive) Text("L'enregistrement commence maintenant et s'arrête quand tu veux. Pour l'avoir en entier, télécharge plutôt la rediffusion.")
                        Quality.entries.forEach { q ->
                            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { quality = q },
                                verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(quality == q, { quality = q })
                                Column(Modifier.weight(1f)) {
                                    Text(q.label)
                                    Text(q.detail, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        Button(modifier = Modifier.fillMaxWidth(), onClick = {
                            val j = Job(UUID.randomUUID().toString(), v.url, v.title, v.thumb, quality, v.isLive)
                            Store.jobs.add(0, j)
                            DownloadService.start(c, j)
                            info = null; url = ""
                        }) { Text(if (v.isLive) "Enregistrer le direct" else "Télécharger") }
                    }
                }
            }
        }
        if (Store.jobs.isNotEmpty()) item {
            Text("Mes téléchargements", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
        } else if (info == null && !busy) item {
            Text("Dans YouTube ou Facebook, ouvre la vidéo, touche Partager, puis choisis Dloader RS. Ou copie le lien et touche Coller.",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(Store.jobs, key = { it.id }) { JobCard(it) }
    }
}

@Composable
fun JobCard(j: Job) {
    val c = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }

    fun remove() {
        j.deleted = true
        Store.jobs.remove(j)
        Store.save(c)
        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
            Engine.stop(j)
            j.dir.deleteRecursively()
        }
    }
    fun send(action: String) {
        val f = File(j.file)
        if (!f.exists()) { Toast.makeText(c, "Le fichier a été déplacé ou supprimé.", Toast.LENGTH_LONG).show(); return }
        val uri = FileProvider.getUriForFile(c, "ci.kngpa.dloader.files", f)
        val type = if (f.extension == "mp3") "audio/mpeg" else "video/*"
        val i = Intent(action).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (action == Intent.ACTION_VIEW) i.setDataAndType(uri, type)
        else i.setType(type).putExtra(Intent.EXTRA_STREAM, uri)
        try { c.startActivity(if (action == Intent.ACTION_VIEW) i else Intent.createChooser(i, "Partager")) }
        catch (e: ActivityNotFoundException) { Toast.makeText(c, "Aucune app pour lire cette vidéo. Installe VLC.", Toast.LENGTH_LONG).show() }
    }

    Card {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AsyncImage(j.thumb, null, Modifier.size(96.dp, 54.dp).clip(RoundedCornerShape(6.dp))
                    .background(Color(0xFF2A323B)), contentScale = ContentScale.Crop)
                Column(Modifier.padding(start = 12.dp).weight(1f)) {
                    Text(j.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                    val size = remember(j.file, j.status) { File(j.file).length() }
                    Text(if (j.status == Status.DONE) j.quality.label + " · " + DownloadService.size(size) else j.detail,
                        fontSize = 12.sp, color = if (j.status == Status.FAILED && !j.stopRequested) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (j.status == Status.RUNNING || j.status == Status.WAITING || j.status == Status.FINISHING) {
                Spacer(Modifier.height(8.dp))
                if (j.progress >= 0) LinearProgressIndicator({ j.progress / 100 }, Modifier.fillMaxWidth())
                else LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            Row {
                when (j.status) {
                    Status.DONE -> {
                        TextButton({ send(Intent.ACTION_VIEW) }) { Text("Lire") }
                        TextButton({ send(Intent.ACTION_SEND) }) { Text("Partager") }
                        TextButton({ Store.jobs.remove(j); Store.save(c) }) { Text("Retirer") }
                    }
                    Status.FAILED -> {
                        TextButton({ DownloadService.start(c, j) }) { Text(if (j.stopRequested) "Reprendre" else "Réessayer") }
                        TextButton({ remove() }) { Text("Supprimer") }
                    }
                    Status.RUNNING -> {
                        TextButton({
                            if (j.live) { j.status = Status.FINISHING; j.detail = "Finalisation de la vidéo…" }
                            scope.launch { withContext(Dispatchers.IO) { Engine.stop(j) } }
                        }) { Text(if (j.live) "Arrêter et garder" else "Pause") }
                        TextButton({ confirm = true }) { Text("Annuler") }
                    }
                    Status.WAITING -> TextButton({ remove() }) { Text("Annuler") }
                    Status.FINISHING -> {}
                }
            }
        }
    }
    if (confirm) AlertDialog({ confirm = false },
        confirmButton = { TextButton({ confirm = false; remove() }) { Text("Supprimer") } },
        dismissButton = { TextButton({ confirm = false }) { Text("Continuer") } },
        title = { Text("Annuler ce téléchargement ?") },
        text = { Text("Ce qui a déjà été reçu sera effacé.") })
}
