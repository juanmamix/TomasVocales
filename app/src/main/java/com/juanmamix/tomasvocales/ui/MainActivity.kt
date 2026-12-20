package com.juanmamix.tomasvocales.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var repo: SongRepository
    private lateinit var prefs: Prefs
    private lateinit var list: RecyclerView
    private lateinit var empty: TextView
    private lateinit var banner: TextView
    private var songs: List<Song> = emptyList()

    private val pickGuide = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) askName(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        repo = SongRepository(this)
        prefs = Prefs(this)
        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        toolbar.inflateMenu(R.menu.main)
        toolbar.setOnMenuItemClickListener {
            if (it.itemId == R.id.action_calibrate) startActivity(Intent(this, CalibrationActivity::class.java))
            true
        }
        list = findViewById(R.id.list)
        empty = findViewById(R.id.empty)
        banner = findViewById(R.id.banner)
        banner.setOnClickListener { startActivity(Intent(this, CalibrationActivity::class.java)) }
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        findViewById<ExtendedFloatingActionButton>(R.id.fab).setOnClickListener {
            pickGuide.launch(arrayOf("audio/*"))
        }
    }

    override fun onResume() {
        super.onResume()
        banner.visibility = if (prefs.latencyCalibrated) View.GONE else View.VISIBLE
        refresh()
    }

    private fun refresh() {
        lifecycleScope.launch {
            songs = withContext(Dispatchers.IO) { repo.listSongs() }
            adapter.notifyDataSetChanged()
            empty.visibility = if (songs.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun askName(uri: Uri) {
        val suggested = runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()?.substringBeforeLast('.') ?: ""
        val input = EditText(this).apply { setText(suggested); setSelection(text.length); hint = "Nombre de la canción" }
        val box = FrameLayout(this).apply {
            val p = (20 * resources.displayMetrics.density).toInt()
            setPadding(p, p / 2, p, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Nueva canción")
            .setView(box)
            .setPositiveButton("Crear") { _, _ -> create(input.text.toString().trim().ifEmpty { "Canción" }, uri) }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun create(name: String, uri: Uri) {
        val dlg = ProgressDialog(this, "Preparando la guía")
        dlg.update(0f, "Decodificando el audio…")
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    repo.createSong(name, uri) { f -> runOnUiThread { dlg.update(f, "Decodificando el audio… ${(f * 100).toInt()}%") } }
                }
            }
            dlg.dismiss()
            result.onSuccess { openSong(it) }
                .onFailure { Toast.makeText(this@MainActivity, "No se pudo usar ese audio: ${it.message}", Toast.LENGTH_LONG).show() }
            refresh()
        }
    }

    private fun openSong(song: Song) {
        startActivity(Intent(this, SongActivity::class.java).putExtra(SongActivity.EXTRA_SONG, song.id))
    }

    private val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            object : RecyclerView.ViewHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_song, parent, false)) {}

        override fun getItemCount() = songs.size

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val s = songs[position]
            holder.itemView.findViewById<TextView>(R.id.title).text = s.name
            val n = s.takes.size
            holder.itemView.findViewById<TextView>(R.id.subtitle).text =
                "${formatMs(s.durationMs)} · " + (if (n == 1) "1 toma" else "$n tomas") + " · ${s.guideName}"
            holder.itemView.setOnClickListener { openSong(s) }
        }
    }
}
