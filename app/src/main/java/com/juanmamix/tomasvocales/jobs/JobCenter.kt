package com.juanmamix.tomasvocales.jobs

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

enum class JobKind { SEPARATE, TRANSCRIBE, EXPORT, DOWNLOAD, IMPORT, BACKUP }

sealed interface JobStatus {
    data object Running : JobStatus
    data class Done(val result: String? = null) : JobStatus
    data class Failed(val message: String) : JobStatus
}

data class JobInfo(
    val id: String,
    val kind: JobKind,
    val songId: String?,
    val title: String,
    val fraction: Float = 0f,
    val label: String = "",
    val status: JobStatus = JobStatus.Running,
)

/** Lo que recibe un trabajo largo para informar avance y saber si lo cancelaron. */
class JobHandle internal constructor(private val onProgress: (Float, String) -> Unit, private val active: () -> Boolean) {
    fun progress(fraction: Float, label: String) { checkActive(); onProgress(fraction.coerceIn(0f, 1f), label) }
    /** Lanza CancellationException si se canceló. Llamarlo seguido en los bucles pesados. */
    fun checkActive() { if (!active()) throw CancellationException("Cancelado") }
}

/**
 * Trabajos largos (separar, exportar, descargar) que sobreviven a la pantalla que los lanzó.
 * Mientras hay alguno corriendo, [JobService] mantiene la app viva en primer plano con una notificación.
 */
class JobCenter(private val context: Context, private val scope: CoroutineScope) {
    private val _jobs = MutableStateFlow<List<JobInfo>>(emptyList())
    val jobs: StateFlow<List<JobInfo>> = _jobs
    private val running = ConcurrentHashMap<String, Job>()

    /** [block] corre en Dispatchers.Default, es bloqueante, y devuelve un resultado opcional (p. ej. una Uri). */
    fun launch(id: String, kind: JobKind, songId: String?, title: String, block: suspend (JobHandle) -> String?) {
        if (running[id]?.isActive == true) return
        _jobs.update { l -> l.filter { it.id != id } + JobInfo(id, kind, songId, title) }
        val job = scope.launch(Dispatchers.Default) {
            val me = this
            val h = JobHandle({ f, label -> set(id) { it.copy(fraction = f, label = label) } }, { me.isActive })
            try {
                val r = block(h)
                set(id) { it.copy(fraction = 1f, status = JobStatus.Done(r)) }
            } catch (e: CancellationException) {
                _jobs.update { l -> l.filter { it.id != id } }
            } catch (e: Throwable) {
                android.util.Log.e("JobCenter", "Falló $kind", e)
                val msg = if (e is OutOfMemoryError) "No alcanzó la memoria del teléfono" else e.message ?: e.toString()
                set(id) { it.copy(status = JobStatus.Failed(msg)) }
            } finally {
                running.remove(id)
            }
        }
        running[id] = job
        runCatching { JobService.start(context) }
    }

    fun cancel(id: String) { running[id]?.cancel() }
    fun dismiss(id: String) { if (running[id]?.isActive != true) _jobs.update { l -> l.filter { it.id != id } } }
    val anyRunning get() = _jobs.value.any { it.status == JobStatus.Running }

    private fun set(id: String, f: (JobInfo) -> JobInfo) = _jobs.update { l -> l.map { if (it.id == id) f(it) else it } }
}
