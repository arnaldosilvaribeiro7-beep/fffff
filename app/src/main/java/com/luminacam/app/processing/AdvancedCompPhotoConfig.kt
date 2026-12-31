package com.luminacam.app.processing

import android.content.SharedPreferences

/**
 * Configuração interna de fotografia computacional, HDR Scape (Snapseed),
 * Limpeza IA de captura única (Real-ESRGAN-x4plus + NAFNet-SIDD-width32) e visor do LuminaCam.
 */
data class AdvancedCompPhotoConfig(
    // Otimização óptica de cena (métricas clássicas, sem MobileNetV4)
    val aiSceneRecognitionEnabled: Boolean = true,
    // Desfoque de retrato óptico suave (sem MediaPipe)
    val aiPortraitSegEnabled: Boolean = false,
    val portraitBlurStrength: Float = 0.0f,
    // Super-Resolução (Real-ESRGAN-x4plus ONNX quando instalado + Lanczos4 fallback)
    val aiSuperResEnabled: Boolean = true,
    val extraResolutionMultiplier: Float = 1.0f,
    val aiDenoisingEnabled: Boolean = true,
    val aiLowLightEnabled: Boolean = false,
    // Limpeza IA — Processamento avançado de captura única (independente de HDR e multi-quadro)
    // Fluxo obrigatório: Captura única → Super-Resolução (Real-ESRGAN) → NAFNet → Refinamento → Exportação
    val aiCleanupEnabled: Boolean = false,
    val aiCleanupKeepOriginalResolution: Boolean = true,
    // HDR Scape inspirado no Snapseed (tone mapping local real em CIE Lab — independente de Limpeza IA)
    val hdrScapeEnabled: Boolean = false,
    val hdrScapeStrength: Float = 0.55f,
    val hdrScapeDetail: Float = 0.50f,
    val hdrScapeShadowRecovery: Float = 0.55f,
    val hdrScapeHighlightControl: Float = 0.50f,
    val hdrScapeColorPreservation: Float = 0.80f,
    // Assistente de Composição
    val compositionAssistantEnabled: Boolean = false,
    // Fotografia Computacional complementar
    val burstFusionEnabled: Boolean = false,
    val adaptiveSharpeningEnabled: Boolean = true,
    val lensCorrectionEnabled: Boolean = false,
    // HUD Profissional do Visor
    val showFocusPeaking: Boolean = false,
    val showZebraClipping: Boolean = false,
    val showHistogram: Boolean = false,
    // Estilos Fotográficos
    val photographicStyle: PhotographicStyle = PhotographicStyle.NATURAL,
    val styleIntensity: Float = 1.0f
) {
    /**
     * Limpeza IA é estritamente de captura única e nunca força quadros extras ou bracketing.
     */
    val requiresExtraFrames: Boolean
        get() = burstFusionEnabled && !aiCleanupEnabled

    val hasAnyActiveFeature: Boolean
        get() = aiSceneRecognitionEnabled ||
            (aiPortraitSegEnabled && portraitBlurStrength > 0.03f) ||
            aiSuperResEnabled ||
            aiDenoisingEnabled ||
            aiLowLightEnabled ||
            aiCleanupEnabled ||
            hdrScapeEnabled ||
            burstFusionEnabled ||
            adaptiveSharpeningEnabled ||
            lensCorrectionEnabled ||
            photographicStyle != PhotographicStyle.NATURAL

    fun toHdrScapeParams(): HdrScapeParams = HdrScapeParams(
        strength = hdrScapeStrength.coerceIn(0f, 1f),
        detailStructure = hdrScapeDetail.coerceIn(0f, 1f),
        shadowRecovery = hdrScapeShadowRecovery.coerceIn(0f, 1f),
        highlightControl = hdrScapeHighlightControl.coerceIn(0f, 1f),
        colorPreservation = hdrScapeColorPreservation.coerceIn(0f, 1f)
    )

    companion object {
        private const val KEY_AI_SCENE = "adv_ai_scene"
        private const val KEY_AI_PORTRAIT = "adv_ai_portrait"
        private const val KEY_PORTRAIT_BLUR = "adv_portrait_blur"
        private const val KEY_AI_SR = "adv_mf_sr"
        private const val KEY_EXTRA_RES_MULT = "adv_extra_res_mult"
        private const val KEY_AI_DENOISE = "adv_ai_denoise"
        private const val KEY_AI_LOW_LIGHT = "adv_night_mode"
        private const val KEY_AI_CLEANUP_ENABLED = "adv_ai_cleanup_enabled"
        private const val KEY_AI_CLEANUP_KEEP_ORIGINAL = "adv_ai_cleanup_keep_original"
        private const val KEY_HDR_SCAPE_ENABLED = "adv_hdr_scape_enabled"
        private const val KEY_HDR_SCAPE_STRENGTH = "adv_hdr_scape_strength"
        private const val KEY_HDR_SCAPE_DETAIL = "adv_hdr_scape_detail"
        private const val KEY_HDR_SCAPE_SHADOWS = "adv_hdr_scape_shadows"
        private const val KEY_HDR_SCAPE_HIGHLIGHTS = "adv_hdr_scape_highlights"
        private const val KEY_HDR_SCAPE_COLOR = "adv_hdr_scape_color"
        private const val KEY_COMP_ASSIST = "adv_comp_assistant"
        private const val KEY_BURST_FUSION = "adv_burst_fusion"
        private const val KEY_ADAPT_SHARP = "adv_adapt_sharp"
        private const val KEY_LENS_CORR = "adv_lens_corr"
        private const val KEY_FOCUS_PEAKING = "adv_focus_peaking"
        private const val KEY_SHOW_ZEBRA = "adv_show_zebra"
        private const val KEY_PHOTO_STYLE = "adv_photo_style"
        private const val KEY_STYLE_INT = "adv_style_int"

        fun load(prefs: SharedPreferences): AdvancedCompPhotoConfig {
            val styleName = prefs.getString(KEY_PHOTO_STYLE, PhotographicStyle.NATURAL.name)
            return AdvancedCompPhotoConfig(
                aiSceneRecognitionEnabled = prefs.getBoolean(KEY_AI_SCENE, true),
                aiPortraitSegEnabled = prefs.getBoolean(KEY_AI_PORTRAIT, false),
                portraitBlurStrength = prefs.getFloat(KEY_PORTRAIT_BLUR, 0.0f).coerceIn(0f, 1f),
                aiSuperResEnabled = prefs.getBoolean(KEY_AI_SR, true),
                extraResolutionMultiplier = prefs.getFloat(KEY_EXTRA_RES_MULT, 1.0f).coerceIn(1.0f, 4.0f),
                aiDenoisingEnabled = prefs.getBoolean(KEY_AI_DENOISE, true),
                aiLowLightEnabled = prefs.getBoolean(KEY_AI_LOW_LIGHT, false),
                aiCleanupEnabled = prefs.getBoolean(KEY_AI_CLEANUP_ENABLED, false),
                aiCleanupKeepOriginalResolution = prefs.getBoolean(KEY_AI_CLEANUP_KEEP_ORIGINAL, true),
                hdrScapeEnabled = prefs.getBoolean(KEY_HDR_SCAPE_ENABLED, false),
                hdrScapeStrength = prefs.getFloat(KEY_HDR_SCAPE_STRENGTH, 0.55f).coerceIn(0f, 1f),
                hdrScapeDetail = prefs.getFloat(KEY_HDR_SCAPE_DETAIL, 0.50f).coerceIn(0f, 1f),
                hdrScapeShadowRecovery = prefs.getFloat(KEY_HDR_SCAPE_SHADOWS, 0.55f).coerceIn(0f, 1f),
                hdrScapeHighlightControl = prefs.getFloat(KEY_HDR_SCAPE_HIGHLIGHTS, 0.50f).coerceIn(0f, 1f),
                hdrScapeColorPreservation = prefs.getFloat(KEY_HDR_SCAPE_COLOR, 0.80f).coerceIn(0f, 1f),
                compositionAssistantEnabled = prefs.getBoolean(KEY_COMP_ASSIST, false),
                burstFusionEnabled = prefs.getBoolean(KEY_BURST_FUSION, false),
                adaptiveSharpeningEnabled = prefs.getBoolean(KEY_ADAPT_SHARP, true),
                lensCorrectionEnabled = prefs.getBoolean(KEY_LENS_CORR, false),
                showFocusPeaking = prefs.getBoolean(KEY_FOCUS_PEAKING, false),
                showZebraClipping = prefs.getBoolean(KEY_SHOW_ZEBRA, false),
                showHistogram = false,
                photographicStyle = PhotographicStyle.entries.firstOrNull { it.name == styleName } ?: PhotographicStyle.NATURAL,
                styleIntensity = prefs.getFloat(KEY_STYLE_INT, 1.0f).coerceIn(0f, 1.5f)
            )
        }

        fun save(prefs: SharedPreferences, config: AdvancedCompPhotoConfig) {
            prefs.edit()
                .putBoolean(KEY_AI_SCENE, config.aiSceneRecognitionEnabled)
                .putBoolean(KEY_AI_PORTRAIT, config.aiPortraitSegEnabled)
                .putFloat(KEY_PORTRAIT_BLUR, config.portraitBlurStrength.coerceIn(0f, 1f))
                .putBoolean(KEY_AI_SR, config.aiSuperResEnabled)
                .putFloat(KEY_EXTRA_RES_MULT, config.extraResolutionMultiplier.coerceIn(1.0f, 4.0f))
                .putBoolean(KEY_AI_DENOISE, config.aiDenoisingEnabled)
                .putBoolean(KEY_AI_LOW_LIGHT, config.aiLowLightEnabled)
                .putBoolean(KEY_AI_CLEANUP_ENABLED, config.aiCleanupEnabled)
                .putBoolean(KEY_AI_CLEANUP_KEEP_ORIGINAL, config.aiCleanupKeepOriginalResolution)
                .putBoolean(KEY_HDR_SCAPE_ENABLED, config.hdrScapeEnabled)
                .putFloat(KEY_HDR_SCAPE_STRENGTH, config.hdrScapeStrength.coerceIn(0f, 1f))
                .putFloat(KEY_HDR_SCAPE_DETAIL, config.hdrScapeDetail.coerceIn(0f, 1f))
                .putFloat(KEY_HDR_SCAPE_SHADOWS, config.hdrScapeShadowRecovery.coerceIn(0f, 1f))
                .putFloat(KEY_HDR_SCAPE_HIGHLIGHTS, config.hdrScapeHighlightControl.coerceIn(0f, 1f))
                .putFloat(KEY_HDR_SCAPE_COLOR, config.hdrScapeColorPreservation.coerceIn(0f, 1f))
                .putBoolean(KEY_COMP_ASSIST, config.compositionAssistantEnabled)
                .putBoolean(KEY_BURST_FUSION, config.burstFusionEnabled)
                .putBoolean(KEY_ADAPT_SHARP, config.adaptiveSharpeningEnabled)
                .putBoolean(KEY_LENS_CORR, config.lensCorrectionEnabled)
                .putBoolean(KEY_FOCUS_PEAKING, config.showFocusPeaking)
                .putBoolean(KEY_SHOW_ZEBRA, config.showZebraClipping)
                .putString(KEY_PHOTO_STYLE, config.photographicStyle.name)
                .putFloat(KEY_STYLE_INT, config.styleIntensity.coerceIn(0f, 1.5f))
                .apply()
        }
    }
}
