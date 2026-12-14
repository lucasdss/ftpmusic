package com.lucasdss.ftpmusic.app.data.network

import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

/**
 * Probes a candidate server without touching the active configuration.
 *
 * Building a throwaway Retrofit keeps the global base URL / credentials
 * untouched, so a failed "test connection" or connect attempt can never leave
 * the app pointing at a broken server.
 *
 * [headers] are applied only on this probe client (explicit, not the global
 * interceptor singleton) so Connect draft headers can be tested before persist.
 */
@Singleton
class ServerProbe @Inject constructor() {

    /** Throws on any connection/auth failure; returns normally on success. */
    suspend fun ping(
        serverUrl: String,
        username: String,
        password: String,
        headers: List<Pair<String, String>> = emptyList(),
    ) {
        val clientBuilder = OkHttpClient.Builder()
            .addInterceptor(RequestTraceInterceptor())
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
        val sanitized = CustomHeadersInterceptor.sanitizeHeaders(headers)
        if (sanitized.isNotEmpty()) {
            clientBuilder.addInterceptor { chain ->
                val builder = chain.request().newBuilder()
                for ((key, value) in sanitized) {
                    builder.addHeader(key, value)
                }
                chain.proceed(builder.build())
            }
        }
        val api = Retrofit.Builder()
            .baseUrl(serverUrl.trimEnd('/') + "/")
            .client(clientBuilder.build())
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(SubsonicApi::class.java)
        val authHelper = SubsonicAuthHelper()
        val auth = authHelper.buildAuthParams(username, password)
        // Subsonic auth failures are HTTP 200 + status=failed — must read body.
        val response = api.ping(username, auth["t"]!!, auth["s"]!!)
        authHelper.requireOk(response)
    }
}
