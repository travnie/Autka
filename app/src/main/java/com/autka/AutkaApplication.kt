package com.autka

import android.app.Application
import android.content.Context
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import okhttp3.OkHttpClient
import org.maplibre.android.MapLibre

@HiltAndroidApp
class AutkaApplication : Application(), SingletonImageLoader.Factory {
    @Inject lateinit var httpClient: OkHttpClient

    override fun onCreate() {
        super.onCreate()
        MapLibre.getInstance(this)
    }

    override fun newImageLoader(context: Context): ImageLoader =
        ImageLoader.Builder(context)
            .components { add(OkHttpNetworkFetcherFactory(callFactory = { httpClient })) }
            .build()
}
