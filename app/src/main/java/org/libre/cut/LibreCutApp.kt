package org.libre.cut

import android.app.Application
import android.content.ComponentCallbacks2
import org.libre.cut.engine.MediaDecoder
import org.libre.cut.engine.ProjectRepository
import org.libre.cut.engine.UriGrantManager
import org.libre.cut.engine.ai.AutoCaptionEngine
import org.libre.cut.engine.ai.PersonCutoutEngine

class LibreCutApp : Application() {
    lateinit var uriGrantManager: UriGrantManager
        private set
    lateinit var projectRepository: ProjectRepository
        private set
    lateinit var mediaDecoder: MediaDecoder
        private set
    lateinit var personCutoutEngine: PersonCutoutEngine
        private set
    lateinit var autoCaptionEngine: AutoCaptionEngine
        private set

    override fun onCreate() {
        super.onCreate()
        uriGrantManager = UriGrantManager(this)
        projectRepository = ProjectRepository(this, uriGrantManager)
        mediaDecoder = MediaDecoder(this)
        personCutoutEngine = PersonCutoutEngine(this)
        autoCaptionEngine = AutoCaptionEngine(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            mediaDecoder.flushMemoryCaches()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        mediaDecoder.flushMemoryCaches()
    }
}
