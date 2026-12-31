package com.phairplay.util

import com.phairplay.settings.AppSettings
import com.phairplay.settings.SettingsRepository

/**
 * Decides whether the LAN diagnostics server runs for the current settings.
 *
 * WHY a separate object: `PhairPlayService.kt` sits on the frozen-size baseline,
 * so the enable/token logic lives here and the service calls it on the same
 * single line it used to call [DiagnosticsServer.start] directly.
 *
 * OFF by default (OP-01): with the switch off nothing binds 8099, so a LAN peer
 * cannot observe casting activity. Turning the switch on mints a random token
 * once and persists it; the port then answers only loopback or token-holders.
 */
object DiagnosticsGate {

    suspend fun apply(settings: AppSettings, repository: SettingsRepository) {
        if (!settings.diagnosticsEnabled) {
            DiagnosticsServer.stop()
            DebugLog.log("DIAG", "诊断端口未开启（设置 → 开发者 → 诊断端口）；需要时再打开")
            return
        }
        var token = settings.diagnosticsToken.trim()
        if (!DiagnosticsAuth.isUsableToken(token)) {
            token = DiagnosticsAuth.generate()
            repository.update { it.copy(diagnosticsToken = token) }
        }
        DiagnosticsServer.start(token)
    }

    /** Stops the port; used when receivers stop. */
    fun stop() = DiagnosticsServer.stop()
}
