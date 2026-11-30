package com.autka.di

import com.autka.BuildConfig
import com.autka.data.access.AccessSession
import com.autka.data.access.AutkaAccess
import com.autka.data.remote.backend.BackendApi
import com.autka.data.remote.rates.NbpApi
import com.autka.data.remote.vin.VpicApi
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    @Provides
    @Singleton
    fun provideOkHttp(access: AccessSession): OkHttpClient {
        val logging = HttpLoggingInterceptor().apply {
            level = if (BuildConfig.DEBUG) {
                HttpLoggingInterceptor.Level.BASIC
            } else {
                HttpLoggingInterceptor.Level.NONE
            }
        }
        return OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                if (!AutkaAccess.enabled || !AutkaAccess.owns(request.url)) {
                    return@addInterceptor chain.proceed(request)
                }
                val token = access.accessToken() ?: throw IOException("Autka sign-in required")
                val authorized = request.newBuilder().header("Authorization", "Bearer $token").build()
                val response = chain.proceed(authorized)
                if (response.code == 401) {
                    try {
                        access.reject(token)
                    } catch (failure: IOException) {
                        response.close()
                        throw failure
                    }
                }
                response
            }
            .addInterceptor(logging)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    @Provides
    @Singleton
    fun provideNbpApi(client: OkHttpClient, json: Json): NbpApi =
        Retrofit.Builder()
            .baseUrl("https://api.nbp.pl/api/")
            .client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(NbpApi::class.java)

    @Provides
    @Singleton
    fun provideBackendApi(client: OkHttpClient, json: Json): BackendApi =
        Retrofit.Builder()
            // The deployed Worker URL. For local `wrangler dev` on an emulator use
            // "http://10.0.2.2:8787/"; override per build type/flavor for production.
            .baseUrl(BuildConfig.BACKEND_BASE_URL)
            .client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(BackendApi::class.java)

    @Provides
    @Singleton
    fun provideVpicApi(client: OkHttpClient, json: Json): VpicApi =
        Retrofit.Builder()
            .baseUrl("https://vpic.nhtsa.dot.gov/api/")
            .client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(VpicApi::class.java)
}
