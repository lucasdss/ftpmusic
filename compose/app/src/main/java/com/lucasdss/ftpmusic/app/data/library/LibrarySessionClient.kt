package com.lucasdss.ftpmusic.app.data.library

import com.lucasdss.ftpmusic.app.data.network.RequestTraceInterceptor
import com.lucasdss.ftpmusic.app.data.network.SubsonicAuthHelper
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.di.DynamicBaseUrl
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

class LibrarySessionException(val code: Int, val error: String) : Exception(error)

interface LibrarySessionApi {
    fun signedIn(): Boolean
    fun start(label: String): LibraryPairStart
    fun list(): List<LibraryPairSession>
    fun revoke(id: String)
    fun stopAll()
}

@Singleton
class LibrarySessionClient @Inject constructor(
    private val storage: SecureStorage,
    private val auth: SubsonicAuthHelper,
) : LibrarySessionApi {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val http = OkHttpClient.Builder()
        .addInterceptor(RequestTraceInterceptor())
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    override fun signedIn(): Boolean = storage.get(SecureStorage.KEY_USERNAME).orEmpty().isNotBlank()

    override fun start(label: String): LibraryPairStart {
        val body = JSONObject().put("label", label.take(64)).toString().toRequestBody(jsonMedia)
        val req = Request.Builder().url(sessionsUrl()).post(body).build()
        return execute(req) { LibrarySessionJson.parseStart(it) }
    }

    override fun list(): List<LibraryPairSession> {
        val req = Request.Builder().url(sessionsUrl()).get().build()
        return execute(req) { LibrarySessionJson.parseList(it) }
    }

    override fun revoke(id: String) {
        val req = Request.Builder().url(sessionUrl(id)).delete().build()
        executeNoBody(req)
    }

    override fun stopAll() {
        val req = Request.Builder().url(sessionsUrl()).delete().build()
        executeNoBody(req)
    }

    private fun sessionsUrl() = base().newBuilder()
        .addPathSegments("rest/ext/library/sessions")
        .apply { authParams().forEach { addQueryParameter(it.key, it.value) } }
        .build()

    private fun sessionUrl(id: String) = base().newBuilder()
        .addPathSegments("rest/ext/library/sessions")
        .addPathSegment(id)
        .apply { authParams().forEach { addQueryParameter(it.key, it.value) } }
        .build()

    private fun base() = DynamicBaseUrl.url.trimEnd('/').toHttpUrlOrNull()
        ?: throw LibrarySessionException(0, "server not configured")

    private fun authParams(): Map<String, String> {
        val user = storage.get(SecureStorage.KEY_USERNAME).orEmpty()
        val pass = storage.get(SecureStorage.KEY_PASSWORD).orEmpty()
        return auth.buildAuthParams(user, pass)
    }

    private fun <T> execute(req: Request, parse: (String) -> T): T {
        http.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw LibrarySessionException(resp.code, LibrarySessionJson.parseError(raw))
            }
            return parse(raw)
        }
    }

    private fun executeNoBody(req: Request) {
        http.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw LibrarySessionException(resp.code, LibrarySessionJson.parseError(raw))
            }
        }
    }
}
