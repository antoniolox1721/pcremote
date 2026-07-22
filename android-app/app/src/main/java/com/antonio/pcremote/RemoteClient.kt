package com.antonio.pcremote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class RemoteClient {
    private val client = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    suspend fun sendCommand(settings: RemoteSettings, command: String): Result<Unit> =
        postJson(settings, "/$command", null).map {}

    suspend fun getJson(settings: RemoteSettings, path: String): Result<JSONObject> =
        withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder()
                    .url(url(settings, path))
                    .header("X-Auth-Token", settings.token)
                    .get()
                    .build()
                execute(request)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    suspend fun postJson(settings: RemoteSettings, path: String, json: JSONObject?): Result<JSONObject> =
        withContext(Dispatchers.IO) {
            try {
                val body = (json ?: JSONObject()).toString().toRequestBody("application/json".toMediaType())
                val request = Request.Builder()
                    .url(url(settings, path))
                    .header("X-Auth-Token", settings.token)
                    .post(body)
                    .build()
                execute(request)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    /** For binary responses (e.g. /screen), not JSON. */
    suspend fun getBytes(settings: RemoteSettings, path: String): Result<ByteArray> =
        withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder()
                    .url(url(settings, path))
                    .header("X-Auth-Token", settings.token)
                    .get()
                    .build()
                client.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        Result.success(response.body?.bytes() ?: ByteArray(0))
                    } else {
                        val text = response.body?.string()?.takeIf { it.isNotBlank() } ?: "{}"
                        val message = try { JSONObject(text).optString("error", "HTTP ${response.code}") } catch (e: Exception) { "HTTP ${response.code}" }
                        Result.failure(Exception(message))
                    }
                }
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    private fun execute(request: Request): Result<JSONObject> =
        client.newCall(request).execute().use { response ->
            val text = response.body?.string()?.takeIf { it.isNotBlank() } ?: "{}"
            val json = try {
                JSONObject(text)
            } catch (e: Exception) {
                return@use Result.failure<JSONObject>(e)
            }
            if (response.isSuccessful) {
                Result.success(json)
            } else {
                Result.failure(Exception(json.optString("error", "HTTP ${response.code}")))
            }
        }

    private fun url(settings: RemoteSettings, path: String) =
        "http://${settings.host}:${settings.port}$path"
}
