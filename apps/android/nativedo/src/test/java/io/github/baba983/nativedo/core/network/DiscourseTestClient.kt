package io.github.baba983.nativedo.core.network

import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.io.File
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.QueueDispatcher
import retrofit2.Retrofit

internal fun MockWebServer.discourseClient(): DiscourseApiClient {
    // An unexpected extra request should fail the test rather than wait for another answer.
    (dispatcher as QueueDispatcher).setFailFast(true)
    val service = Retrofit.Builder()
        .baseUrl(url("/"))
        .addConverterFactory(NetworkJson.instance.asConverterFactory("application/json".toMediaType()))
        .build()
        .create(DiscourseApiService::class.java)
    return DiscourseApiClient(service)
}

internal fun MockWebServer.enqueueFixture(name: String) {
    val root = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "fixtures/discourse").isDirectory }
    val body = File(root, "fixtures/discourse/$name").readText()
    enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(body))
}
