@file:OptIn(ExperimentalSharedTransitionApi::class)

package com.juanmamix.tomasvocales.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.juanmamix.tomasvocales.App
import com.juanmamix.tomasvocales.ai.AiModel
import com.juanmamix.tomasvocales.ai.ModelStore
import com.juanmamix.tomasvocales.audio.AudioRoute
import com.juanmamix.tomasvocales.audio.LatencyTest
import com.juanmamix.tomasvocales.audio.RangeTest
import com.juanmamix.tomasvocales.data.Backup
import com.juanmamix.tomasvocales.data.LibraryItem
import com.juanmamix.tomasvocales.data.Song
import com.juanmamix.tomasvocales.data.VocalRange
import com.juanmamix.tomasvocales.data.YouTubeRef
import com.juanmamix.tomasvocales.jobs.JobKind
import com.juanmamix.tomasvocales.jobs.JobStatus
import com.juanmamix.tomasvocales.music.Catalog
import com.juanmamix.tomasvocales.music.MidiExport
import com.juanmamix.tomasvocales.net.BuscadorDeLetras
import com.juanmamix.tomasvocales.record.RecPhase
import com.juanmamix.tomasvocales.video.TakesPreview
import com.juanmamix.tomasvocales.video.VideoPreview
import com.juanmamix.tomasvocales.video.VideoPreviews
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Lo que llegó por «Compartir con…», esperando a que alguien lo atienda. */
sealed interface Shared {
    data class Video(val id: String) : Shared
    data class File(val uri: Uri) : Shared
}
val incoming = MutableStateFlow<Shared?>(null)

private fun NavController.ir(route: String) = navigate(route) { launchSingleTop = true }
/** Vuelve a la biblioteca y abre la canción recién creada. */
private fun NavController.abrir(id: String) = navigate(R0.cancion(id)) { popUpTo(R0.BIBLIOTECA); launchSingleTop = true }

@Composable
fun AppNav(loading: Boolean) {
    val nav = rememberNavController()
    val imp: ImportViewModel = viewModel()
    SharedTransitionLayout(Modifier.fillMaxSize().background(Ink.fondo)) {
        CompositionLocalProvider(LocalShared provides this) {
            NavHost(
                nav, R0.BIBLIOTECA, Modifier.fillMaxSize(),
                enterTransition = { fadeIn(tween(220, 60, Curva)) }, exitTransition = { fadeOut(tween(120, easing = Curva)) },
                popEnterTransition = { fadeIn(tween(220, 60, Curva)) }, popExitTransition = { fadeOut(tween(120, easing = Curva)) },
            ) {
                ruta(R0.BIBLIOTECA) { Biblioteca(nav, imp, loading) }
                ruta(R0.NUEVA) { Nueva(nav, imp) }
                ruta(R0.PISTAS) { Pistas(nav, imp) }
                ruta(R0.REPERTORIO) { Repertorio(nav, imp) }
                ruta(R0.AJUSTES) { Ajustes(nav) }
                ruta(R0.RANGO) { Rango(nav) }
                ruta(R0.CALIBRAR) { Calibrar(nav) }
                ruta("cancion/{id}") { Cancion(nav, imp, it.s("id")) }
                ruta("tomas/{id}/{v}") { Tomas(nav, it.s("id"), it.s("v")) }
                composable("grabar/{id}/{v}?from={from}&ensayo={ensayo}", listOf(navArgument("from") { type = NavType.LongType; defaultValue = 0L }, navArgument("ensayo") { type = NavType.BoolType; defaultValue = false })) { Con(this) { Grabar(nav, it.s("id"), it.s("v"), it.arguments!!.getLong("from"), it.arguments!!.getBoolean("ensayo")) } }
                ruta("mezcla/{id}") { Mezcla(nav, it.s("id")) }
                ruta("partes/{id}") { Partes(nav, it.s("id")) }
                ruta("video/{id}") { Video(nav, it.s("id")) }
                ruta("buscar?q={q}") { Buscar(nav, it.arguments?.getString("q").orEmpty()) }
                ruta("letra/{id}") { BuscarLetra(nav, it.s("id")) }
                ruta("web?u={u}") { Navegador(nav, imp, it.s("u")) }
                ruta("youtube/{id}") { val id = it.s("id"); val s by App.repo.flow(id).collectAsStateWithLifecycle(App.repo.get(id)); s?.let { x -> YouTubeScreen(x.title, x.youtube, { nav.popBackStack() }, { r -> App.repo.update(id) { c -> c.copy(youtube = r) } }) } }
            }
        }
    }
    if (!loading) Recibir(nav, imp)
}

private fun NavBackStackEntry.s(k: String) = arguments!!.getString(k)!!
private fun NavGraphBuilder.ruta(r: String, c: @Composable (NavBackStackEntry) -> Unit) = composable(r) { Con(this) { c(it) } }
@Composable private fun Con(scope: AnimatedContentScope, c: @Composable () -> Unit) = CompositionLocalProvider(LocalVisibility provides scope) { Box(Modifier.fillMaxSize().background(Ink.fondo)) { c() } }

/** Reloj de pantalla: por cuadro mientras suena; quieto, solo cuando el transporte avisa (al saltar). */
@Composable
private fun reloj(vm: PlayerViewModel): State<Long> {
    val playing by vm.playing.collectAsStateWithLifecycle(); val t by vm.transport.collectAsStateWithLifecycle()
    val s = remember { mutableLongStateOf(0L) }
    LaunchedEffect(playing, t) { if (playing) while (true) withFrameNanos { s.longValue = vm.ms() } else t?.state?.collect { s.longValue = vm.ms() } }
    return s
}

@Composable
private fun NoApagar(on: Boolean) { val v = LocalView.current; DisposableEffect(on) { v.keepScreenOn = on; onDispose { v.keepScreenOn = false } } }

private fun Context.has(vararg p: String) = p.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }

/** Pide permisos la primera vez; si ya fueron negados para siempre, lleva a los ajustes de la app. */
@Composable
private fun permisos(vararg p: String): Pair<Boolean, () -> Unit> {
    val ctx = LocalContext.current; var ok by remember { mutableStateOf(ctx.has(*p)) }; var asked by remember { mutableStateOf(false) }
    val l = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { ok = ctx.has(*p); asked = true }
    val o = LocalLifecycleOwner.current
    LaunchedEffect(o) { o.lifecycle.currentStateFlow.collect { if (it == androidx.lifecycle.Lifecycle.State.RESUMED) ok = ctx.has(*p) } }
    return ok to {
        val act = ctx as? android.app.Activity
        if (asked && act != null && p.none { act.shouldShowRequestPermissionRationale(it) }) ctx.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", ctx.packageName, null)))
        else l.launch(arrayOf(*p))
    }
}

@Composable
private fun avisos(): () -> Unit {
    val ctx = LocalContext.current
    val l = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    return { if (android.os.Build.VERSION.SDK_INT >= 33 && !ctx.has(Manifest.permission.POST_NOTIFICATIONS)) l.launch(Manifest.permission.POST_NOTIFICATIONS) }
}

@Composable
private fun Biblioteca(nav: NavController, imp: ImportViewModel, loading: Boolean) {
    val items by App.repo.items.collectAsStateWithLifecycle(); val st by App.prefs.settings.collectAsStateWithLifecycle()
    val ctx = LocalContext.current; val scope = rememberCoroutineScope()
    var copy by remember { mutableStateOf<String?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { u ->
        val id = copy; copy = null
        if (u != null && id != null) App.jobs.launch("bk:$id", JobKind.BACKUP, id, "Guardando la copia") { h ->
            ctx.contentResolver.openOutputStream(u, "wt")!!.use { o -> Backup.write(App.repo, id, o) { h.progress(it, "Guardando la copia") } }; null
        }
    }
    LibraryScreen(items, st.range != null, loading, LibraryActions(
        open = { nav.ir(R0.cancion(it)) }, new = { imp.reset(null); nav.ir(R0.NUEVA) }, catalog = { imp.reset(null); nav.ir(R0.REPERTORIO) }, settings = { nav.ir(R0.AJUSTES) }, range = { nav.ir(R0.RANGO) },
        rename = { id, n -> App.repo.update(id) { it.copy(title = n) } },
        delete = { id -> scope.launch(Dispatchers.IO) { App.repo.deleteSong(id) } },
        duplicate = { id -> scope.launch(Dispatchers.IO) { duplicate(id) } },
        backup = { id -> copy = id; save.launch((App.repo.get(id)?.title ?: "cancion").replace(Regex("[^\\p{L}\\p{N} _-]"), "") + ".coro") },
        reload = { scope.launch(Dispatchers.IO) { App.repo.loadAll() } },
    ))
}

private fun duplicate(id: String) {
    val s = App.repo.get(id) ?: return
    val n = com.juanmamix.tomasvocales.data.SongRepository.newId()
    s.sources.forEach { App.repo.file(id, it.file).copyTo(App.repo.file(n, it.file).also { f -> f.parentFile!!.mkdirs() }) }
    App.repo.create(s.copy(id = n, title = "${s.title} (copia)", createdAt = System.currentTimeMillis(), voices = s.voices.map { it.copy(takes = emptyList(), finalTakeId = null) }, stash = emptyMap()))
}

private val SCORE_MIME = arrayOf("*/*")

@Composable
private fun Nueva(nav: NavController, imp: ImportViewModel) {
    val busy by imp.busy.collectAsStateWithLifecycle(); val err by imp.error.collectAsStateWithLifecycle(); val whole by imp.whole.collectAsStateWithLifecycle()
    val notify = avisos()
    val audio = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) imp.openWhole(u) }
    val score = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) imp.openScore(u) { nav.ir(R0.PISTAS) } }
    val stems = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { l -> if (l.isNotEmpty()) imp.openStems(l) { nav.ir(R0.PISTAS) } }
    NewSongScreen(
        { nav.popBackStack() }, { audio.launch(arrayOf("audio/*", "video/mp4", "application/ogg")) }, { stems.launch(arrayOf("audio/*", "application/ogg")) }, { score.launch(SCORE_MIME) },
        { nav.ir(R0.REPERTORIO) }, { imp.target?.let { nav.popBackStack() } ?: nav.abrir(imp.blank()) }, busy, err, { nav.ir(R0.buscar("")) },
    )
    whole?.let { s -> Separar(s, { notify(); Work.separate(s.id); imp.whole.value = null; nav.abrir(s.id) }, { imp.whole.value = null; nav.abrir(s.id) }) }
}

/** Después de abrir un audio entero: ¿lo separo? */
@Composable
fun Separar(s: Song, yes: () -> Unit, no: () -> Unit) = Hoja(no, "¿Separo la voz?", pie = { Banda("Separar «${s.title}»", yes) }) {
    val ready = remember { runCatching { ModelStore.isReady(App.context, AiModel.SEPARATION) }.getOrDefault(false) }
    T("Saco la voz por un lado y los instrumentos por otro, y escribo la melodía como notas. Lo hago en el teléfono: puede tardar varios minutos" + (if (ready) "." else ", y la primera vez bajo 30 MB.") + " Podés seguir usando otras apps.", Tipo.cuerpo, Modifier.padding(horizontal = Margen), Ink.tenue)
    T("Si en la grabación ya canta un coro, sale todo el coro junto: para tener cada voz aparte hace falta un MIDI, una partitura o las pistas.", Tipo.dato, Modifier.padding(horizontal = Margen, vertical = 12.dp))
    Tecla("Usarla así como está", no, Modifier.padding(horizontal = Margen - 12.dp), height = 56.dp)
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun Pistas(nav: NavController, imp: ImportViewModel) {
    val title by imp.title.collectAsStateWithLifecycle(); val tracks by imp.tracks.collectAsStateWithLifecycle(); val on by imp.listening.collectAsStateWithLifecycle()
    val busy by imp.busy.collectAsStateWithLifecycle(); val err by imp.error.collectAsStateWithLifecycle()
    PauseOnLeave(imp::stopListening)
    TracksScreen(title, { imp.title.value = it }, tracks, on, { nav.popBackStack() }, imp::change, imp::listen, imp::split, { imp.done { nav.abrir(it) } }, busy ?: err, imp.target != null)
}

@Composable
private fun Repertorio(nav: NavController, imp: ImportViewModel) {
    val list = remember { Catalog.entries() }; val on by imp.listening.collectAsStateWithLifecycle()
    PauseOnLeave(imp::stopListening)
    val busy by imp.busy.collectAsStateWithLifecycle(); val err by imp.error.collectAsStateWithLifecycle(); val ctx = LocalContext.current
    val score = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) imp.openScore(u) { nav.ir(R0.PISTAS) } }
    val audio = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) imp.openWhole(u) { nav.ir(R0.NUEVA) } }
    CatalogScreen(
        list, on, { nav.popBackStack() }, imp::listenCatalog, { imp.useCatalog(it) { id -> nav.abrir(id) } },
        { imp.want(it); score.launch(SCORE_MIME) }, { imp.want(it); audio.launch(arrayOf("audio/*", "application/ogg")) }, { imp.want(it); nav.ir(R0.buscar("${it.title} ${it.artist}")) },
        { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, YouTube.search("${it.artist} ${it.title} official video"))) } }, busy, err,
    )
}

@Composable
private fun Buscar(nav: NavController, q: String) = BuscarScreen(q, false, EstadoLetras.Nada, false, { nav.popBackStack() }, { nav.ir(R0.web(paginaDePrueba ?: it)) }, {}, { _, _ -> })

@Composable
private fun BuscarLetra(nav: NavController, id: String) {
    val s by App.repo.flow(id).collectAsStateWithLifecycle(App.repo.get(id)); val song = s ?: return
    var st by remember { mutableStateOf<EstadoLetras>(EstadoLetras.Nada) }; val scope = rememberCoroutineScope()
    BuscarScreen(
        listOf(song.title, song.subtitle).filter { it.isNotBlank() }.joinToString(" "), true, st, song.voices.any { song.partOf(it) != null }, { nav.popBackStack() }, { nav.ir(R0.web(it)) },
        { q ->
            st = EstadoLetras.Buscando
            scope.launch { st = withContext(Dispatchers.IO) { runCatching { BuscadorDeLetras.buscar(q, song.durationMs) } }.fold({ EstadoLetras.Listo(it) }, { EstadoLetras.Falla(it.message ?: "No pude buscar") }) }
        },
        { l, timed -> App.scope.launch(Dispatchers.Default) { App.repo.update(id) { withLyrics(it, if (timed) l.synced!! else l.plain.orEmpty()) } }; nav.popBackStack() },
    )
}

@Composable
private fun Navegador(nav: NavController, imp: ImportViewModel, url: String) {
    val busy by imp.busy.collectAsStateWithLifecycle(); val err by imp.error.collectAsStateWithLifecycle()
    DisposableEffect(Unit) { imp.error.value = null; onDispose { } }
    NavegadorScreen(url, busy, err, { nav.popBackStack() }) { u, agent, cookie, referer, disp -> imp.fromWeb(u, agent, cookie, referer, disp, { nav.ir(R0.PISTAS) }, { nav.ir(R0.PISTAS) }) }
}

@Composable
private fun Partes(nav: NavController, id: String) {
    val vm = viewModel { PartsVM(id) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    PauseOnLeave(vm::pause)
    val u = ui ?: return
    NoApagar(u.playing)
    PartsScreen(u, reloj(vm), PartsActions({ nav.popBackStack() }, vm::range, vm::seek, vm::playPause, vm::idea, { vm.focus(it); nav.popBackStack() }, { vm.remove(it) }, { vm.use(); nav.popBackStack() }))
}

@Composable
private fun Cancion(nav: NavController, imp: ImportViewModel, id: String) {
    val vm = viewModel(key = "c$id") { SongVM(id) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val ctx = LocalContext.current; val notify = avisos()
    val fail by vm.failure.collectAsStateWithLifecycle()
    var add by remember { mutableStateOf(false) }
    val score = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) { imp.reset(id); imp.openScore(u) { nav.ir(R0.PISTAS) } } }
    val stems = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { l -> if (l.isNotEmpty()) { imp.reset(id); imp.openStems(l) { nav.ir(R0.PISTAS) } } }
    val midi = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/midi")) { u ->
        val s = vm.song.value; val sc = s?.score
        if (u != null && sc != null) App.scope.launch(Dispatchers.IO) { runCatching { ctx.contentResolver.openOutputStream(u, "wt")!!.use { it.write(MidiExport.write(sc, s.voices.mapNotNull { v -> v.partId?.let { p -> p to s.transposeOf(v) } }.toMap())) } } }
    }
    PauseOnLeave(vm::pause)
    val u = ui ?: return
    NoApagar(u.playing)
    SongScreen(u, reloj(vm), SongActions(
        back = { nav.popBackStack() }, voice = { nav.ir(R0.tomas(id, it)) }, record = { nav.ir(R0.grabar(id, it)) }, mix = { nav.ir(R0.mezcla(id)) }, video = { nav.ir(R0.video(id)) },
        playPause = vm::playPause, seek = vm::seek, toggleVoice = vm::toggle, setKey = { k -> vm.update { it.copy(transpose = k.coerceIn(-12, 12)) } }, setOctave = { v, o -> vm.update { s -> s.copy(voices = s.voices.map { if (it.id == v) it.copy(octaveShift = o) else it }) } },
        applyFit = vm::applyFit, measureRange = { nav.ir(R0.RANGO) }, addVoice = vm::addVoice, editVoice = { v -> vm.update { s -> s.copy(voices = s.voices.map { if (it.id == v.id) it.copy(name = v.name, initial = v.initial, colorIndex = v.colorIndex) else it }) } },
        removeVoice = vm::removeVoice, move = vm::move, duplicateVoice = vm::duplicateVoice, pasteLyrics = { vm.pasteLyrics(it) }, youtube = { nav.ir(R0.youtube(id)) }, addTracks = { add = true },
        separate = { notify(); vm.separate() }, transcribe = { notify(); vm.transcribe(it) }, parts = { nav.ir(R0.partes(id)) }, whole = { vm.update { com.juanmamix.tomasvocales.data.Songs.focus(it, null) } }, cancelJob = { u.job?.let { App.jobs.cancel(it.id) } }, dismissJob = { u.job?.let { App.jobs.dismiss(it.id) } },
        findLyrics = { nav.ir(R0.letra(id)) },
        exportMidi = { midi.launch(u.song.title.replace(Regex("[^\\p{L}\\p{N} _-]"), "") + ".mid") },
    ))
    if (fail != null) Hoja({ vm.failure.value = null }, "No suena") { T(fail!!, Tipo.cuerpo, Modifier.padding(Margen)) }
    if (add) Hoja({ add = false }, "Sumar pistas") {
        Opcion("Buscar en internet", { add = false; imp.reset(id); nav.ir(R0.buscar(listOf(u.song.title, u.song.subtitle).filter { it.isNotBlank() }.joinToString(" "))) }, G.PLUS, "MIDI, partituras y pistas")
        Opcion("Un MIDI o una partitura", { add = false; score.launch(SCORE_MIME) }, detail = ".mid, .kar o MusicXML")
        Opcion("Audios", { add = false; stems.launch(arrayOf("audio/*", "application/ogg")) }, detail = "La base, o una voz por archivo")
        Spacer(Modifier.height(16.dp))
    }
    val err by imp.error.collectAsStateWithLifecycle()
    if (err != null && imp.target == id) Hoja({ imp.error.value = null }, "No pude abrirlo") { T(err!!, Tipo.cuerpo, Modifier.padding(Margen)) }
}

@Composable
private fun Grabar(nav: NavController, id: String, voice: String, from: Long, ensayo: Boolean) {
    val vm = viewModel { RecordVM(id, voice, from) }
    val s by vm.song.collectAsStateWithLifecycle(); val rec by vm.ctl.state.collectAsStateWithLifecycle(); val st by App.prefs.settings.collectAsStateWithLifecycle()
    val ens by vm.rehearsing.collectAsStateWithLifecycle(); val bk by vm.backing.collectAsStateWithLifecycle()
    val start by vm.start.collectAsStateWithLifecycle(); val lines by vm.lines.collectAsStateWithLifecycle()
    val (ok, ask) = permisos(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
    LaunchedEffect(Unit) { if (!ok) ask() }
    // Quien entró a ensayar no tiene que tocar otra vez. Una sola: al volver de otra pantalla no arranca solo.
    var pendiente by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(ensayo) }
    LaunchedEffect(ok) { if (ok && pendiente) { pendiente = false; vm.rehearse(true) } }
    val song = s ?: return; val v = song.voice(voice) ?: return
    val owner = LocalLifecycleOwner.current
    val live = rec.phase != RecPhase.IDLE && rec.phase != RecPhase.ERROR
    NoApagar(true)
    // Si la app se va a segundo plano, la toma se cierra y se guarda: la cámara se corta igual.
    DisposableEffect(owner) {
        val o = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) when (vm.ctl.state.value.phase) { RecPhase.RECORDING -> vm.ctl.stop(); RecPhase.COUNT_IN, RecPhase.PREPARING, RecPhase.REHEARSING -> { vm.rehearsing.value = false; vm.ctl.discard() }; else -> {} } }
        owner.lifecycle.addObserver(o); onDispose { owner.lifecycle.removeObserver(o) }
    }
    fun tomas() { nav.navigate(R0.tomas(id, voice)) { popUpTo(R0.cancion(id)) { inclusive = false }; popUpTo("cancion/{id}") } }
    val clock = rememberClock(live) { vm.ms() }
    LaunchedEffect(start) { if (!live) (clock as? androidx.compose.runtime.MutableLongState)?.longValue = start }
    RecordScreen(RecordUi(song, v, rec, lines, v.guidePreset, st.metronome, st.countInBeats, start, ok, ens, bk), clock, { vm.trail }, RecordActions(
        back = { nav.popBackStack() }, start = vm::record, stop = vm.ctl::stop, discard = vm.ctl::discard, preset = vm::preset,
        metronome = { m -> App.prefs.update { it.copy(metronome = m) } }, countIn = { n -> App.prefs.update { it.copy(countInBeats = n) } }, from = { vm.start.value = it },
        calibrate = { nav.ir(R0.CALIBRAR) }, askPermission = ask, listen = ::tomas, again = vm::record, makeFinal = { vm.makeFinal(); nav.popBackStack() },
        rehearse = vm::rehearse, backing = vm::backing, jump = vm::jump,
    )) { m ->
        val ctx = LocalContext.current
        val view = remember { PreviewView(ctx).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE; scaleType = PreviewView.ScaleType.FILL_CENTER } }
        LaunchedEffect(view) { vm.ctl.bindCamera(owner, view.surfaceProvider) }
        AndroidView({ view }, m)
    }
}

/** Superficie de video esclava de un transporte. Se rehace con [key]; los cambios de la canción van por update. */
@Composable
private fun <P : VideoPreview> Superficie(key: Any?, song: Song, modifier: Modifier, make: () -> P, sync: (P) -> Unit = {}) {
    var preview by remember { mutableStateOf<P?>(null) }
    val ctx = LocalContext.current
    var surface by remember { mutableStateOf<Triple<android.view.Surface, Int, Int>?>(null) }
    val view = remember {
        SurfaceView(ctx).apply {
            holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(h: SurfaceHolder) {}
                override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, hh: Int) { android.util.Log.i("Superficie", "lista ${w}x$hh, vista previa=${preview != null}"); surface = Triple(h.surface, w, hh); preview?.setSurface(h.surface, w, hh) }
                // Tiene que soltarse ANTES de volver de acá: después la superficie ya no existe.
                override fun surfaceDestroyed(h: SurfaceHolder) { surface = null; preview?.setSurface(null, 0, 0) }
            })
        }
    }
    DisposableEffect(key) {
        val p = make(); preview = p
        android.util.Log.i("Superficie", "vista previa creada, superficie=${surface != null}")
        surface?.let { p.setSurface(it.first, it.second, it.third) }
        onDispose { preview = null; p.setSurface(null, 0, 0); p.release() }
    }
    // Con la pantalla quieta, nadie pide el dibujo que le da vida a la superficie: pedirlo hasta que exista.
    LaunchedEffect(view) {
        repeat(20) {
            kotlinx.coroutines.delay(250)
            if (surface != null) return@LaunchedEffect
            android.util.Log.i("Superficie", "falta: unida=${view.isAttachedToWindow} visible=${view.isShown} ${view.width}x${view.height}")
            view.requestLayout(); view.invalidate()
        }
    }
    LaunchedEffect(preview, song) { preview?.let { it.update(song); sync(it) } }
    AndroidView({ view }, modifier)
}

@Composable
private fun Tomas(nav: NavController, id: String, voice: String) {
    val vm = viewModel { TakesVM(id, voice) }
    val ui by vm.ui.collectAsStateWithLifecycle(); val t by vm.transport.collectAsStateWithLifecycle()
    PauseOnLeave(vm::pause)
    val u = ui ?: return
    NoApagar(u.playing)
    TakesScreen(u, reloj(vm), TakesActions(
        back = { nav.popBackStack() }, side = vm::side, assign = vm::assign, play = vm::playPause, seek = vm::seek, guide = vm::guide, loop = vm::loop, trim = vm::trim, resetTrim = vm::resetTrim, autoTrim = vm::autoTrim,
        markIn = vm::markIn, markOut = vm::markOut, nudge = vm::nudge, makeFinal = vm::makeFinal, trash = vm::trash,
        record = { from -> nav.navigate(R0.grabar(id, voice, from)) { popUpTo("tomas/{id}/{v}") { inclusive = true } } },
        rehearse = { nav.navigate(R0.grabar(id, voice, 0, true)) { popUpTo("tomas/{id}/{v}") { inclusive = true } } },
    )) { m ->
        val tr = t; val pair = listOfNotNull(u.a?.takeIf { it.hasVideo }?.id, u.b?.takeIf { it.hasVideo }?.id).distinct()
        if (tr != null && pair.isNotEmpty()) Superficie<TakesPreview>(tr to pair.toSet(), u.song, m, { VideoPreviews.takes(App.context, App.repo, u.song, voice, pair, tr) }) { p -> u.active?.takeIf { it.hasVideo }?.let { p.show(it.id) } }
        val act = u.active?.id
        LaunchedEffect(act) { }
    }
}

@Composable
private fun Mezcla(nav: NavController, id: String) {
    val vm = viewModel { MixVM(id) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    var levels by remember { mutableStateOf(emptyMap<String, Float>()) }
    val u = ui ?: return
    LaunchedEffect(u.playing) { if (u.playing) while (true) { levels = vm.levels(); delay(50) } else levels = emptyMap() }
    PauseOnLeave(vm::pause); NoApagar(u.playing)
    val loud = levels.maxByOrNull { it.value }?.takeIf { it.value >= .99f }?.let { u.song.voice(it.key)?.name }
    MixScreen(u.copy(levels = levels, clipping = loud), reloj(vm), MixActions(
        back = { nav.popBackStack() }, play = vm::playPause, seek = vm::seek, gain = { v, g -> vm.voice(v) { it.copy(gain = g) } }, pan = { v, p -> vm.voice(v) { it.copy(pan = p) } }, mute = { v -> vm.voice(v) { it.copy(muted = !it.muted) } },
        solo = { v -> vm.solo.value = if (vm.solo.value == v) null else v }, guide = { g -> vm.update { it.copy(mix = it.mix.copy(guideGain = g)) } }, reverb = { r -> vm.update { it.copy(mix = it.mix.copy(reverb = r)) } },
        size = { r -> vm.update { it.copy(mix = it.mix.copy(reverbSize = r)) } }, auto = { a -> vm.update { it.copy(mix = it.mix.copy(autoLevel = a)) } }, spread = { vm.spread() },
    ))
}

@Composable
private fun Video(nav: NavController, id: String) {
    val vm = viewModel { VideoVM(id) }
    val ui by vm.ui.collectAsStateWithLifecycle(); val t by vm.transport.collectAsStateWithLifecycle()
    val ctx = LocalContext.current; val notify = avisos()
    PauseOnLeave(vm::pause)
    val u = ui ?: return
    NoApagar(u.playing)
    VideoScreen(u, reloj(vm), VideoActions(
        back = { if (u.job != null && u.job.status != JobStatus.Running) vm.dismiss(); nav.popBackStack() }, play = vm::playPause, seek = vm::seek, layout = { vm.layout(it) }, swap = { a, b -> vm.swap(a, b) }, framing = { v, f -> vm.framing(v, f) },
        export = { notify(); vm.export() }, parts = { nav.ir(R0.partes(id)) }, cancel = vm::cancel, dismiss = vm::dismiss,
        watch = { x -> runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(x), "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) } },
        share = { x -> ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, Uri.parse(x)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null)) },
    )) { m ->
        val tr = t
        if (tr != null) Superficie(tr, u.song, m, { VideoPreviews.grid(App.context, App.repo, u.song, tr) })
    }
}

@Composable
private fun Rango(nav: NavController) {
    val test = remember { RangeTest(App.context) }
    val st by test.state.collectAsStateWithLifecycle(); val saved by App.prefs.settings.collectAsStateWithLifecycle()
    var result by remember { mutableStateOf<VocalRange?>(null) }
    var few by remember { mutableStateOf(false) }
    val (ok, ask) = permisos(Manifest.permission.RECORD_AUDIO)
    PauseOnLeave { test.stop() }; NoApagar(st.running)
    RangeScreen(if (few && !st.running) st.copy(error = "Llegué a escuchar muy pocas notas. Probá de nuevo, sosteniendo cada una un momento.") else st, saved.range, result, { nav.popBackStack() },
        { if (ok) { result = null; few = false; test.start() } else ask() }, { test.stop(); result = test.result(); few = result == null }) {
        val r = result; if (r != null) { App.prefs.update { it.copy(range = r) }; nav.popBackStack() }
    }
}

@Composable
private fun Calibrar(nav: NavController) {
    val ctx = LocalContext.current; val test = remember { LatencyTest(App.context) }
    val st by test.state.collectAsStateWithLifecycle(); val s by App.prefs.settings.collectAsStateWithLifecycle()
    val route by remember { AudioRoute.flow(ctx) }.collectAsStateWithLifecycle(null)
    val (ok, ask) = permisos(Manifest.permission.RECORD_AUDIO)
    PauseOnLeave { test.stop() }; NoApagar(st.running)
    var measured by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(st.latencyMs) { val l = st.latencyMs; val k = measured; if (l != null && k != null) App.prefs.update { it.copy(latencyByRoute = it.latencyByRoute + (k to l)) } }
    CalibrateScreen(st, route?.label, route?.isHeadphones == true, route?.let { s.latencyByRoute[it.key] }, s.cameraDelayMs, { nav.popBackStack() }, { touch -> if (ok || touch) { measured = route?.key; test.start(touch) } else ask() }, { test.stop() }, test::tap) { d -> App.prefs.update { it.copy(cameraDelayMs = d.coerceIn(-300.0, 500.0)) } }
}

@Composable
private fun Ajustes(nav: NavController) {
    val ctx = LocalContext.current; val scope = rememberCoroutineScope()
    val s by App.prefs.settings.collectAsStateWithLifecycle(); val items by App.repo.items.collectAsStateWithLifecycle()
    val route by remember { AudioRoute.flow(ctx) }.collectAsStateWithLifecycle(null)
    var used by remember { mutableLongStateOf(0L) }; var model by remember { mutableStateOf(ModelStore.isReady(ctx, AiModel.SEPARATION)) }
    LaunchedEffect(items) { used = withContext(Dispatchers.IO) { items.sumOf { App.repo.sizeBytes(it.id) } } }
    val now = remember { System.currentTimeMillis() }
    val trash = remember(items) {
        items.mapNotNull { (it as? LibraryItem.Ok)?.song }.flatMap { x -> x.voices.flatMap { v -> v.takes.filter { it.deletedAt != null }.map { t ->
            val d = (30 - (now - t.deletedAt!!) / 86_400_000L).coerceAtLeast(0); TrashItem(x.id, v.id, t.id, "${v.name}, toma ${t.number}", "${x.title} · se borra en $d días")
        } } }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) App.jobs.launch("rest", JobKind.IMPORT, null, "Abriendo la copia") { h -> ctx.contentResolver.openInputStream(u)!!.use { i -> Backup.read(App.repo, i) { h.progress(0f, "${peso(it)} leídos") } }.id }
    }
    val job by App.jobs.jobs.collectAsStateWithLifecycle()
    val j = job.firstOrNull { it.id == "rest" }
    LaunchedEffect(j?.status) { (j?.status as? JobStatus.Done)?.result?.let { App.jobs.dismiss("rest"); nav.navigate(R0.cancion(it)) { popUpTo(R0.BIBLIOTECA) } } }
    SettingsScreen(s, route?.label, route?.let { s.latencyByRoute[it.key] }, used, trash, model, { nav.popBackStack() }, { nav.ir(R0.RANGO) }, { nav.ir(R0.CALIBRAR) }, { App.repo.restoreTake(it.songId, it.voiceId, it.takeId) },
        { scope.launch(Dispatchers.IO) { App.repo.purgeTrash(0) } }, { open.launch(arrayOf("*/*")) }, { ModelStore.delete(ctx, AiModel.SEPARATION); model = false })
    if (j != null && j.status !is JobStatus.Done) Hoja({ if (j.status != JobStatus.Running) App.jobs.dismiss("rest") }, "Copia de seguridad") { JobLine(j, { App.jobs.cancel("rest") }, { App.jobs.dismiss("rest") }); Spacer(Modifier.height(24.dp)) }
}

/** «Compartir con Tomas Vocales»: un link de YouTube, un audio o un MIDI. */
@Composable
private fun Recibir(nav: NavController, imp: ImportViewModel) {
    val x by incoming.collectAsStateWithLifecycle(); val items by App.repo.items.collectAsStateWithLifecycle()
    when (val e = x) {
        is Shared.File -> LaunchedEffect(e) {
            incoming.value = null; imp.reset(null); nav.ir(R0.NUEVA)
            if (imp.looksLikeScore(e.uri)) imp.openScore(e.uri) { nav.ir(R0.PISTAS) } else imp.openWhole(e.uri)
        }
        is Shared.Video -> Hoja({ incoming.value = null }, "¿De qué canción es?") {
            for (s in items.mapNotNull { (it as? LibraryItem.Ok)?.song }.take(30)) Opcion(s.title, { App.repo.update(s.id) { it.copy(youtube = YouTubeRef(e.id)) }; incoming.value = null; nav.abrir(s.id); nav.ir(R0.youtube(s.id)) })
            Opcion("Una canción nueva", { val id = imp.blank(); App.repo.update(id) { it.copy(youtube = YouTubeRef(e.id)) }; incoming.value = null; nav.abrir(id) }, G.PLUS)
        }
        null -> {}
    }
}
