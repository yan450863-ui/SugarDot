package io.github.jackwener.dsh.core.update

sealed interface EngineUpdateError {
    data object Network : EngineUpdateError
    data object Dns : EngineUpdateError
    data object Connect : EngineUpdateError
    data object Tls : EngineUpdateError
    data object Timeout : EngineUpdateError
    data class Http(val code: Int) : EngineUpdateError
    data object Package : EngineUpdateError
    data object Space : EngineUpdateError
    data object Start : EngineUpdateError
}
