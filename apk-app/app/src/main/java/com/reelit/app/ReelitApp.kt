package com.reelit.app

import android.app.Application
import android.os.Build
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import com.reelit.app.auth.SessionManager
import com.reelit.app.data.LocalStore
import com.reelit.app.data.NetworkModule
import com.reelit.app.data.RedditRepository
import com.reelit.app.data.RedgifsResolver
import com.reelit.app.media.MediaDownloader
import com.reelit.app.media.ReelPlayerPool

class ReelitApp : Application(), SingletonImageLoader.Factory {

    lateinit var sessionManager: SessionManager
        private set
    lateinit var localStore: LocalStore
        private set
    lateinit var networkModule: NetworkModule
        private set
    lateinit var redgifsResolver: RedgifsResolver
        private set
    lateinit var redditRepository: RedditRepository
        private set
    lateinit var playerPool: ReelPlayerPool
        private set
    lateinit var mediaDownloader: MediaDownloader
        private set

    override fun onCreate() {
        super.onCreate()
        sessionManager = SessionManager(this)
        localStore = LocalStore(this)
        networkModule = NetworkModule(
            sessionManager = sessionManager,
            initialDohEnabled = localStore.dohEnabled.value
        )
        redgifsResolver = RedgifsResolver(networkModule)
        redditRepository = RedditRepository(
            networkModule = networkModule,
            sessionManager = sessionManager,
            localStore = localStore
        )
        playerPool = ReelPlayerPool(
            context = this,
            okHttpClientProvider = { networkModule.getMediaClient() }
        )
        mediaDownloader = MediaDownloader(
            context = this,
            okHttpClientProvider = { networkModule.getMediaClient() }
        )
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        return ImageLoader.Builder(context)
            .components {
                add(
                    OkHttpNetworkFetcherFactory(
                        callFactory = {
                            okhttp3.Call.Factory { request ->
                                networkModule.getMediaClient().newCall(request)
                            }
                        }
                    )
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    add(AnimatedImageDecoder.Factory())
                } else {
                    add(GifDecoder.Factory())
                }
            }
            .crossfade(200)
            .build()
    }
}
