package com.juanmamix.tomasvocales.ui

import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.juanmamix.tomasvocales.R
import com.juanmamix.tomasvocales.data.Prefs
import com.juanmamix.tomasvocales.data.Song
import com.juanmamix.tomasvocales.data.SongRepository
import com.juanmamix.tomasvocales.data.Take
import com.juanmamix.tomasvocales.video.GridExporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SongActivity : AppCompatActivity() {

    private lateinit var repo: SongRepository
    private lateinit var prefs: Prefs
    private lateinit var song: Song
    private lateinit var toolbar: MaterialToolbar
    private lateinit var empty: TextView
    private lateinit var banner: TextView
    private var exporting = false
    private val dateFmt = SimpleDateFormat("d/M HH:mm", Locale.getDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_song)
        repo = SongRepository(this)
        prefs = Prefs(this)
        val id = intent.getStringExtra(EXTRA_SONG) ?: return finish()
        song = runCatching { repo.load(id) }.getOrElse { return finish() }

        toolbar = findViewById(R.id.toolbar)
        toolbar.setNavigationIcon(R.drawable.ic_back)
        toolbar.setNavigationOnClickListener { finish() }
        toolbar.inflateMenu(R.menu.song)
        toolbar.setOnMenuItemClickListener {
            when (it.itemId) {
                R.id.action_export -> export()
                R.id.action_listen_all -> listen(null)
                R.id.action_rename -> rename()
                R.id.action_calibrate -> startActivity(Intent(this, CalibrationActivity::class.java))
                R.id.action_delete -> confirmDeleteSong()
            }
            true
        }
        empty = findViewById(R.id.empty)
        banner = findViewById(R.id.banner)
        banner.setOnClickListener { startActivity(Intent(this, CalibrationActivity::class.java)) }
        val list = findViewById<RecyclerView>(R.id.list)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        findViewById<ExtendedFloatingActionButton>(R.id.fab).setOnClickListener { record(null) }
    }

    override fun onResume() {
        super.onResume()
        song = runCatching { repo.load(song.id) }.getOrElse { return finish() }
        banner.visibility = if (prefs.latencyCalibrated) View.GONE else View.VISIBLE
        bind()
    }

    private fun bind() {
        toolbar.title = song.name
        toolbar.subtitle = "${song.guideName} · ${formatMs(song.durationMs)}"
        adapter.notifyDataSetChanged()
        empty.visibility = if (song.takes.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun record(replace: Take?) {
        startActivity(
            Intent(this, RecordActivity::class.java)
                .putExtra(RecordActivity.EXTRA_SONG, song.id)
                .putExtra(RecordActivity.EXTRA_REPLACE, replace?.id)
        )
    }

    private fun listen(take: Take?) {
        if (song.takes.isEmpty()) return
        startActivity(
            Intent(this, PreviewActivity::class.java)
                .putExtra(PreviewActivity.EXTRA_SONG, song.id)
                .putExtra(PreviewActivity.EXTRA_TAKE, take?.id)
        )
    }

    private fun confirmRedo(take: Take) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Regrabar toma ${take.number}")
            .setMessage("La toma actual se reemplaza recién cuando termines de grabar la nueva.")
            .setPositiveButton("Regrabar") { _, _ -> record(take) }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun confirmDelete(take: Take) {
        MaterialAlertDialogBuilder(this)
            .setTitle("¿Borrar toma ${take.number}?")
            .setPositiveButton("Borrar") { _, _ ->
                repo.deleteTake(song, take)
                bind()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun confirmDeleteSong() {
        MaterialAlertDialogBuilder(this)
            .setTitle("¿Borrar «${song.name}»?")
            .setMessage("Se borran la guía y todas las tomas.")
            .setPositiveButton("Borrar") { _, _ ->
                repo.deleteSong(song)
                finish()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun rename() {
        val input = EditText(this).apply { setText(song.name); setSelection(text.length) }
        val box = FrameLayout(this).apply {
            val p = (20 * resources.displayMetrics.density).toInt()
            setPadding(p, p / 2, p, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Renombrar")
            .setView(box)
            .setPositiveButton("Guardar") { _, _ ->
                song.name = input.text.toString().trim().ifEmpty { song.name }
                repo.save(song)
                bind()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun export() {
        if (exporting) return
        if (song.takes.isEmpty()) {
            Toast.makeText(this, "Primero grabá alguna toma", Toast.LENGTH_SHORT).show()
            return
        }
        exporting = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val dlg = ProgressDialog(this, "Exportando video")
        dlg.update(0f, "Preparando…")
        val snapshot = song
        lifecycleScope.launch {
            val result = withContext(Dispatchers.Default) {
                runCatching {
                    val dir = File(cacheDir, "export").apply { deleteRecursively(); mkdirs() }
                    val out = File(dir, safeName(snapshot.name) + ".mp4")
                    GridExporter(repo).export(snapshot, out, prefs.cameraDelayMs) { f, label ->
                        runOnUiThread { dlg.update(f, label) }
                    }
                    runOnUiThread { dlg.update(1f, "Guardando en la galería…") }
                    val uri = saveToGallery(out, snapshot.name)
                    out.delete()
                    uri
                }
            }
            dlg.dismiss()
            exporting = false
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            result.onSuccess { showExported(it) }
                .onFailure {
                    MaterialAlertDialogBuilder(this@SongActivity)
                        .setTitle("No se pudo exportar")
                        .setMessage(it.message ?: it.toString())
                        .setPositiveButton("OK", null)
                        .show()
                }
        }
    }

    private fun saveToGallery(file: File, name: String): Uri {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "${safeName(name)}-$stamp.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/TomasVocales")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("No se pudo crear el archivo en la galería")
        contentResolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
        values.clear()
        values.put(MediaStore.Video.Media.IS_PENDING, 0)
        contentResolver.update(uri, values, null, null)
        return uri
    }

    private fun showExported(uri: Uri) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Video listo")
            .setMessage("Se guardó en Películas/TomasVocales.")
            .setPositiveButton("Ver") { _, _ ->
                runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                }
            }
            .setNeutralButton("Compartir") { _, _ ->
                val send = Intent(Intent.ACTION_SEND).setType("video/mp4")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                startActivity(Intent.createChooser(send, "Compartir video"))
            }
            .setNegativeButton("Cerrar", null)
            .show()
    }

    private fun safeName(s: String) = s.replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim().ifEmpty { "tomas" }

    private val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            object : RecyclerView.ViewHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_take, parent, false)) {}

        override fun getItemCount() = song.takes.size

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val t = song.takes[position]
            val v = holder.itemView
            v.findViewById<TextView>(R.id.title).text = "Toma ${t.number}"
            val len = t.vocalFrames * 1000 / song.sampleRate.coerceAtLeast(1)
            v.findViewById<TextView>(R.id.subtitle).text =
                "${formatMs(len)} · ${dateFmt.format(Date(t.createdAt))} · latencia ${t.latencyMs.toInt()} ms"
            v.findViewById<ImageButton>(R.id.play).setOnClickListener { listen(t) }
            v.findViewById<ImageButton>(R.id.redo).setOnClickListener { confirmRedo(t) }
            v.findViewById<ImageButton>(R.id.delete).setOnClickListener { confirmDelete(t) }
        }
    }

    companion object {
        const val EXTRA_SONG = "song"
    }
}
