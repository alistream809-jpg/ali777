package com.motionai.app.data

import com.google.firebase.auth.FirebaseAuth
import com.motionai.app.BuildConfig
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.tasks.await
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class BackendApi {
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(120, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS).build()

    private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resumeWithException(e) }
            override fun onResponse(call: Call, response: Response) { cont.resume(response) }
        })
        cont.invokeOnCancellation { cancel() }
    }

    private suspend fun token(force: Boolean): String {
        val user = FirebaseAuth.getInstance().currentUser ?: throw BackendException("auth", "You are signed out.")
        return user.getIdToken(force).await().token ?: throw BackendException("auth", "Could not get a login token.")
    }

    private suspend fun request(method: String, path: String, body: String?): String {
        val base = BuildConfig.BACKEND_URL.trim().trimEnd('/')
        if (base.isEmpty()) throw BackendException("not_configured", "Backend URL is not configured in this build (set the BACKEND_URL secret and rebuild).")
        var force = false
        for (attempt in 0..1) {
            val rb = body?.toRequestBody("application/json".toMediaType())
            val req = Request.Builder().url(base + path).header("Authorization", "Bearer ${token(force)}").method(method, rb).build()
            val resp = try { client.newCall(req).await() } catch (e: IOException) {
                throw BackendException("network", "Network problem. Check your connection and try again.")
            }
            resp.use { r ->
                val text = r.body?.string().orEmpty()
                if (r.code == 401 && attempt == 0) { force = true } else {
                    if (!r.isSuccessful) throw parseError(r.code, text)
                    return text
                }
            }
        }
        throw BackendException("auth", "Authentication with the backend failed. Sign out and in again.")
    }

    private fun parseError(status: Int, text: String): BackendException = try {
        val o: JsonObject = Json.parseToJsonElement(text).jsonObject
        BackendException(o["code"]?.jsonPrimitive?.content ?: "error", o["error"]?.jsonPrimitive?.content ?: "Server error $status", status)
    } catch (e: Exception) { BackendException("error", "Server error $status", status) }

    suspend fun chat(req: ChatReq): ChatRes =
        AppJson.decodeFromString(request("POST", "/v1/chat", AppJson.encodeToString(ChatReq.serializer(), req)))

    suspend fun status(): List<ProviderStatus> =
        AppJson.decodeFromString<StatusRes>(request("GET", "/v1/status", null)).providers

    suspend fun usage(): UsageRes = AppJson.decodeFromString(request("GET", "/v1/usage", null))

    suspend fun imageEdit(req: ImageEditReq): ImageEditRes =
        AppJson.decodeFromString(request("POST", "/v1/image-edit", AppJson.encodeToString(ImageEditReq.serializer(), req)))
}
