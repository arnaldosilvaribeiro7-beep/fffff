package com.luminacam.app.camera

import android.content.SharedPreferences

/**
 * Modo de exposição explícito (única fonte de verdade para AE vs. ISO/Obturador manual).
 */
enum class ExposureControlMode {
    AUTO,
    MANUAL
}

/**
 * Modo de balanço de branco explícito.
 */
enum class WhiteBalanceControlMode(val label: String) {
    AUTO("Automático"),
    LOCKED("Travado")
}

/**
 * Modo de foco explícito.
 */
enum class FocusControlMode(val label: String) {
    CONTINUOUS_AUTO("Contínuo"),
    MANUAL_LOCK("Travado")
}

/**
 * Valores efetivamente reportados pelo hardware (TotalCaptureResult) via Camera2.
 * Mantidos separados dos valores solicitados pelo usuário para nunca enganar a interface.
 */
data class CameraHardwareFeedback(
    val stateVersion: Long = 0L,
    val acceptedAeMode: Int? = null,
    val acceptedIso: Int? = null,
    val acceptedShutterNs: Long? = null,
    val acceptedAwbLocked: Boolean? = null,
    val acceptedAfMode: Int? = null,
    val isManualActiveOnSensor: Boolean = false,
    val mismatchWarning: String? = null
) {
    val acceptedShutterMs: Float?
        get() = acceptedShutterNs?.let { it / 1_000_000f }
}

/**
 * Estado único e imutável das configurações de câmera/exposição do LuminaCam.
 * Separa claramente:
 * - Modo (AUTO / MANUAL)
 * - Valores solicitados pelo usuário
 * - Versão monotônica (impede callbacks antigos de sobrescreverem mudanças recentes)
 */
data class CameraSettingsState(
    val exposureMode: ExposureControlMode = ExposureControlMode.AUTO,
    val requestedIso: Int = 400,
    val requestedShutterMs: Float = 16f,
    val requestedExposureCompNormalized: Float = 0f,
    val whiteBalanceMode: WhiteBalanceControlMode = WhiteBalanceControlMode.AUTO,
    val focusMode: FocusControlMode = FocusControlMode.CONTINUOUS_AUTO,
    val stateVersion: Long = 1L
) {
    val isManualExposure: Boolean
        get() = exposureMode == ExposureControlMode.MANUAL

    fun clampedFor(caps: SensorCapabilities?): CameraSettingsState {
        val clampedIso = caps?.isoRange?.let { requestedIso.coerceIn(it.lower, it.upper) }
            ?: requestedIso.coerceIn(50, 6400)
        val clampedShutterMs = caps?.exposureTimeRangeNs?.let { range ->
            val minMs = (range.lower / 1_000_000f).coerceAtLeast(0.05f)
            val maxMs = (range.upper / 1_000_000f).coerceAtLeast(minMs)
            requestedShutterMs.coerceIn(minMs, maxMs)
        } ?: requestedShutterMs.coerceIn(0.5f, 1000f)
        return copy(
            requestedIso = clampedIso,
            requestedShutterMs = clampedShutterMs,
            requestedExposureCompNormalized = requestedExposureCompNormalized.coerceIn(-1f, 1f)
        )
    }

    fun requestedShutterNsFor(caps: SensorCapabilities?): Long {
        val rawNs = (requestedShutterMs * 1_000_000f).toLong().coerceAtLeast(50_000L)
        return caps?.exposureTimeRangeNs?.let { rawNs.coerceIn(it.lower, it.upper) } ?: rawNs
    }

    fun withBump(transform: CameraSettingsState.() -> CameraSettingsState): CameraSettingsState {
        return this.transform().copy(stateVersion = this.stateVersion + 1L)
    }

    companion object {
        private const val KEY_EXPOSURE_MODE = "cam_state_exp_mode"
        private const val KEY_MANUAL_EXP_ENABLED_LEGACY = "manual_exp_enabled"
        private const val KEY_MANUAL_ISO = "manual_iso"
        private const val KEY_MANUAL_SHUTTER_MS = "manual_shutter_ms"
        private const val KEY_EXPOSURE_COMP = "exposure_comp"
        private const val KEY_WB_MODE = "cam_state_wb_mode"
        private const val KEY_FOCUS_MODE = "cam_state_focus_mode"

        fun load(prefs: SharedPreferences): CameraSettingsState {
            val expModeName = prefs.getString(KEY_EXPOSURE_MODE, null)
            val expMode = when {
                expModeName != null ->
                    ExposureControlMode.entries.firstOrNull { it.name == expModeName }
                        ?: ExposureControlMode.AUTO
                prefs.getBoolean(KEY_MANUAL_EXP_ENABLED_LEGACY, false) -> ExposureControlMode.MANUAL
                else -> ExposureControlMode.AUTO
            }
            val wbName = prefs.getString(KEY_WB_MODE, WhiteBalanceControlMode.AUTO.name)
            val focusName = prefs.getString(KEY_FOCUS_MODE, FocusControlMode.CONTINUOUS_AUTO.name)
            return CameraSettingsState(
                exposureMode = expMode,
                requestedIso = prefs.getInt(KEY_MANUAL_ISO, 400).coerceIn(50, 12800),
                requestedShutterMs = prefs.getFloat(KEY_MANUAL_SHUTTER_MS, 16f).coerceIn(0.05f, 1000f),
                requestedExposureCompNormalized = prefs.getFloat(KEY_EXPOSURE_COMP, 0f).coerceIn(-1f, 1f),
                whiteBalanceMode = WhiteBalanceControlMode.entries.firstOrNull { it.name == wbName }
                    ?: WhiteBalanceControlMode.AUTO,
                focusMode = FocusControlMode.entries.firstOrNull { it.name == focusName }
                    ?: FocusControlMode.CONTINUOUS_AUTO,
                stateVersion = 1L
            )
        }

        fun save(prefs: SharedPreferences, state: CameraSettingsState) {
            prefs.edit()
                .putString(KEY_EXPOSURE_MODE, state.exposureMode.name)
                .putBoolean(KEY_MANUAL_EXP_ENABLED_LEGACY, state.isManualExposure)
                .putInt(KEY_MANUAL_ISO, state.requestedIso)
                .putFloat(KEY_MANUAL_SHUTTER_MS, state.requestedShutterMs)
                .putFloat(KEY_EXPOSURE_COMP, state.requestedExposureCompNormalized)
                .putString(KEY_WB_MODE, state.whiteBalanceMode.name)
                .putString(KEY_FOCUS_MODE, state.focusMode.name)
                .apply()
        }
    }
}
