package com.juanmamix.tomasvocales

import android.app.Application
import com.juanmamix.tomasvocales.data.Prefs
import com.juanmamix.tomasvocales.data.SongRepository
import com.juanmamix.tomasvocales.jobs.JobCenter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Dueña de las instancias únicas. */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        context = this
        repo = SongRepository(filesDir)
        prefs = Prefs(this)
        jobs = JobCenter(this, scope)
    }

    companion object {
        lateinit var context: android.content.Context
        /** La biblioteca ya se leyó en este proceso. */
        @Volatile var loaded = false
        lateinit var repo: SongRepository
        lateinit var prefs: Prefs
        lateinit var jobs: JobCenter
        /** Sobrevive a las pantallas: acá se guardan las tomas. */
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    }
}
