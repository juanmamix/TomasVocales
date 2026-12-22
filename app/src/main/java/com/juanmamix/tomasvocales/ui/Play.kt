package com.juanmamix.tomasvocales.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewModelScope
import com.juanmamix.tomasvocales.App
import com.juanmamix.tomasvocales.audio.MixTrack
import com.juanmamix.tomasvocales.audio.Transport
import com.juanmamix.tomasvocales.audio.Transports
import com.juanmamix.tomasvocales.data.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Pantalla con sonido. Arma el [Transport] fuera del hilo principal y lo rehace solo si cambió algo que
 * se oye ([key]); el volumen, el paneo y los silencios se aplican en vivo con [live].
 */
@OptIn(ExperimentalCoroutinesApi::class)
abstract class PlayerViewModel(songId: String) : SongViewModel(songId) {
    private val _t = MutableStateFlow<Transport?>(null)
    val transport: StateFlow<Transport?> = _t
    val preparing = MutableStateFlow(true)
    val failure = MutableStateFlow<String?>(null)
    /** Tocó «escuchar» antes de que estuviera listo: arranca solo apenas se pueda. */
    private val want = MutableStateFlow(false)
    val playing: StateFlow<Boolean> = _t.flatMapLatest { t -> t?.state?.map { it.playing } ?: want }.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    private var lastFrame = 0L

    abstract fun key(s: Song): Any?
    /** Bloqueante: puede sintetizar. */
    abstract fun tracks(s: Song): List<MixTrack>
    /** Con el transporte recién armado y ante cada cambio de la canción. */
    open fun live(t: Transport, s: Song) {}
    open fun reverb(s: Song): Pair<Float, Float> = 0f to .6f

    /** Llamar al final del init de la subclase. */
    protected fun begin() {
        viewModelScope.launch {
            song.filterNotNull().distinctUntilChangedBy { key(it) to it.lengthFrames }.collectLatest { rebuild(it) }
        }
        viewModelScope.launch { song.filterNotNull().collectLatest { s -> _t.value?.let { applyLive(it, s) } } }
    }

    protected suspend fun rebuild(s0: Song) {
        preparing.value = true; failure.value = null
        val t0 = android.os.SystemClock.uptimeMillis()
        try {
            val l = withContext(Dispatchers.Default) { tracks(s0) }
            // Pudo cambiar el volumen mientras se sintetizaba.
            val s = song.value ?: s0
            val (wet, size) = reverb(s)
            val old = _t.value
            val was = old?.state?.value?.playing == true
            if (old != null) lastFrame = old.positionFrames()
            val t = Transports.create(App.context, s.sampleRate, s.lengthFrames, l, wet, size)
            t.seek(lastFrame.coerceIn(0, s.lengthFrames)); applyLive(t, s)
            _t.value = t
            android.util.Log.i("Player", "${javaClass.simpleName}: listo en ${android.os.SystemClock.uptimeMillis() - t0} ms")
            old?.release()
            if (was || want.value) t.play()
            want.value = false
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) {
            android.util.Log.e("Player", "No se pudo preparar el sonido", e)
            want.value = false
            failure.value = e.message ?: "No pude preparar el sonido"
        } finally { withContext(NonCancellable) { preparing.value = false } }
    }

    private fun applyLive(t: Transport, s: Song) {
        // Con un tramo elegido, se escucha en bucle solo ese tramo.
        val a = s.layout.rangeInFrame; val b = s.layout.rangeOutFrame
        if (a != null && b != null && b > a) t.setLoop(a, b) else t.setLoop(null, null)
        live(t, s)
    }

    fun ms(): Long { val t = _t.value ?: return 0; return t.positionFrames() * 1000 / t.sampleRate }
    fun playPause() {
        val t = _t.value
        if (t == null) { if (preparing.value) want.value = !want.value; return }
        if (t.state.value.playing) t.pause()
        else {
            val st = t.state.value; val a = st.loopIn; val b = st.loopOut; val p = t.positionFrames()
            if (a != null && b != null) { if (p < a || p >= b - t.sampleRate / 10) t.seek(a) }
            else if (p >= st.lengthFrames - t.sampleRate / 10) t.seek(0)
            t.play()
        }
    }
    fun seek(ms: Long) { _t.value?.let { it.seek(ms * it.sampleRate / 1000) } }
    fun pause() { want.value = false; _t.value?.pause() }
    override fun onCleared() { _t.value?.release(); _t.value = null }
}

/** Al irse de la pantalla o de la app, se calla. */
@Composable
fun PauseOnLeave(pause: () -> Unit) {
    val o = LocalLifecycleOwner.current
    DisposableEffect(o) {
        val l = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_PAUSE) pause() }
        o.lifecycle.addObserver(l)
        onDispose { o.lifecycle.removeObserver(l); pause() }
    }
}
