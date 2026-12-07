package com.familytv.tv

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.familytv.tv.slideshow.SlideshowScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // While the slideshow is open the TV must not dim or go to sleep (so the screensaver
        // starts only when another app is in front).
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            TvTheme { SlideshowScreen((application as TvApp).slideshow) }
        }
    }
}
