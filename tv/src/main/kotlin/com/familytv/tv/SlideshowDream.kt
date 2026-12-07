package com.familytv.tv

import android.service.dreams.DreamService
import android.util.Log
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.familytv.tv.slideshow.DreamSlideshow

/**
 * The family slideshow as the TV's screensaver. Any button on the remote ends it.
 * It shows the app's own slideshow ([TvApp.slideshow]), so it goes on from the last photo shown,
 * in the album, order and time per photo chosen, and the phones can still control it.
 *
 * A DreamService is not a lifecycle owner, so it acts as one for Compose: started while dreaming.
 */
class SlideshowDream : DreamService(), LifecycleOwner, SavedStateRegistryOwner {
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedState = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedState.savedStateRegistry

    override fun onCreate() {
        super.onCreate()
        savedState.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        isScreenBright = true
        val slideshow = (application as TvApp).slideshow
        val view = ComposeView(this).apply {
            setViewTreeLifecycleOwner(this@SlideshowDream)
            setViewTreeSavedStateRegistryOwner(this@SlideshowDream)
            setContent { TvTheme { DreamSlideshow(slideshow) } }
        }
        setContentView(view)
        window?.decorView?.let {
            it.setViewTreeLifecycleOwner(this)
            it.setViewTreeSavedStateRegistryOwner(this)
        }
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        Log.i(TAG, "Screensaver started")
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    override fun onDreamingStopped() {
        Log.i(TAG, "Screensaver stopped")
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        super.onDreamingStopped()
    }

    override fun onDestroy() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        super.onDestroy()
    }

    private companion object {
        const val TAG = "FamilyTv"
    }
}
