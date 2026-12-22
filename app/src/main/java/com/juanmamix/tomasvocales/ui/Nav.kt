package com.juanmamix.tomasvocales.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.juanmamix.tomasvocales.App
import com.juanmamix.tomasvocales.data.Song
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/** Rutas de navegación. */
object R0 {
    const val BIBLIOTECA = "biblioteca"
    const val NUEVA = "nueva"
    const val REPERTORIO = "repertorio"
    const val PISTAS = "pistas"
    const val AJUSTES = "ajustes"
    const val RANGO = "rango"
    const val CALIBRAR = "calibrar"
    fun cancion(id: String) = "cancion/$id"
    fun tomas(id: String, voice: String) = "tomas/$id/$voice"
    fun grabar(id: String, voice: String, from: Long = 0, ensayo: Boolean = false) = "grabar/$id/$voice?from=$from&ensayo=$ensayo"
    fun mezcla(id: String) = "mezcla/$id"
    fun video(id: String) = "video/$id"
    fun partes(id: String) = "partes/$id"
    fun youtube(id: String) = "youtube/$id"
    fun buscar(q: String) = "buscar?q=${android.net.Uri.encode(q)}"
    fun letra(id: String) = "letra/$id"
    fun web(url: String) = "web?u=${android.net.Uri.encode(url)}"
}

abstract class SongViewModel(val songId: String) : ViewModel() {
    val repo = App.repo
    val song: StateFlow<Song?> = repo.flow(songId).stateIn(viewModelScope, SharingStarted.Eagerly, repo.get(songId))
    fun update(f: (Song) -> Song) { runCatching { repo.update(songId, f) } }
}
