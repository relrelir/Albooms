package com.familytv.tv

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import com.familytv.shared.FamilyTv
import com.familytv.shared.drive.DriveClient
import com.familytv.tv.drive.DriveAuthInterceptor
import com.familytv.tv.drive.ServiceAccountKey
import com.familytv.tv.drive.ServiceAccountTokens
import com.familytv.tv.slideshow.SlideshowViewModel
import okhttp3.OkHttpClient
import okio.Path.Companion.toOkioPath
import java.util.concurrent.TimeUnit

/** App-wide objects: network clients, Drive access and the photo cache. */
class TvApp : Application(), SingletonImageLoader.Factory {

    /** Plain client. Also used for token requests, so it has no auth interceptor. */
    private val baseHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    /** Null when this build has no service account key. */
    private val tokens: ServiceAccountTokens? by lazy {
        ServiceAccountKey.fromAssets(this)?.let { ServiceAccountTokens(it, baseHttp) }
    }

    /** Adds the access token to Drive API calls. */
    private val driveHttp: OkHttpClient by lazy {
        tokens?.let { baseHttp.newBuilder().addInterceptor(DriveAuthInterceptor(it)).build() } ?: baseHttp
    }

    val drive: DriveClient by lazy { DriveClient(driveHttp) }

    /** True when the build has both the key and the folder ID. */
    val isConfigured: Boolean
        get() = tokens != null && BuildConfig.DRIVE_FOLDER_ID.isNotEmpty()

    /**
     * The slideshow, shared by the app's screen and the screensaver: one Drive list, one Firestore
     * link, and the screensaver goes on from the photo the app showed. It lives as long as the app.
     */
    val slideshow: SlideshowViewModel by lazy { SlideshowViewModel(this) }

    /** Coil loads the photos. Its disk cache is the TV's photo cache, dropping least-recently-used photos. */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components { add(OkHttpNetworkFetcherFactory(callFactory = { driveHttp })) }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("photos").toOkioPath())
                    .maxSizeBytes(FamilyTv.TV_CACHE_MAX_MB * 1024L * 1024L)
                    .build()
            }
            .build()
}
