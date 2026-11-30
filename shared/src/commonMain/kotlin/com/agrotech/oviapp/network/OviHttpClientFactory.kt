package com.agrotech.oviapp.network

import io.ktor.client.HttpClient
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json

object OviHttpClientFactory {
    val defaultJson: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    fun createJsonClient(): HttpClient = HttpClient {
        install(ContentNegotiation) {
            json(defaultJson)
        }
    }
}
