package com.antonio.pcremote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

class RemoteClient {
    private val client = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .build()

    suspend fun sendCommand(settings: RemoteSettings, command: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            try {
                val url = "http://${settings.host}:${settings.port}/$command"
                val request = Request.Builder()
                    .url(url)
                    .header("X-Auth-Token", settings.token)
                    .post("".toRequestBody("text/plain".toMediaType()))
                    .build()

                client.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        Result.success(Unit)
                    } else {
                        Result.failure(Exception("Server returned ${response.code}"))
                    }
                }
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
}
