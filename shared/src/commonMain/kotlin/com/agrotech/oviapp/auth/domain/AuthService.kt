package com.agrotech.oviapp.auth.domain

interface AuthService : AutoCloseable {
    suspend fun login(username: String, password: String): AuthSession
    override fun close() {}
}

open class AuthException(message: String, cause: Throwable? = null) : Exception(message, cause)
class InvalidCredentialsException(message: String) : AuthException(message)
class AuthNetworkException(message: String, cause: Throwable? = null) : AuthException(message, cause)
class AuthServerException(message: String, cause: Throwable? = null) : AuthException(message, cause)
