package com.luminacam.app.processing

import android.content.Context
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.StringReader
import java.io.StringWriter
import java.util.Locale
import java.util.UUID

data class XmlParamMapping(
    val sourceKey: String,
    val mappedTarget: String,
    val appliedValue: String
)

data class XmlImportReport(
    val profile: ProcessingXmlProfile,
    val sourceFormat: String,
    val appliedMappings: List<XmlParamMapping>,
    val unsupportedParameters: List<String>,
    val warnings: List<String>
)

/**
 * Formato XML próprio e documentado do LuminaCam (v2), retrocompatível com v1
 * e com interpretador/mapeador inteligente para parâmetros compatíveis de XMLs GCam/LMC/BSG/AGC.
 */
data class ProcessingXmlProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val version: Int = CURRENT_SCHEMA_VERSION,
    val isDefault: Boolean = false,
    val description: String = "",
    val sourceFormat: String = "LuminaCam v2",
    // Parâmetros de imagem / Lib Patcher
    val noiseReduction: Float = 0.25f,
    val chromaNoiseReduction: Float = 0.48f,
    val sharpness: Float = 0.40f,
    val saturation: Float = 1.05f,
    val contrast: Float = 1.06f,
    val gamma: Float = 1.0f,
    val blackLevel: Float = 0.01f,
    val shadows: Float = 0.12f,
    val highlights: Float = 0.14f,
    val whiteBalanceWarmth: Float = 0.0f,
    val exposureEv: Float = 0.0f,
    // HDR Scape (inspirado no Snapseed)
    val hdrScapeEnabled: Boolean = false,
    val hdrScapeStrength: Float = 0.55f,
    val hdrScapeDetail: Float = 0.50f,
    val hdrScapeShadowRecovery: Float = 0.55f,
    val hdrScapeHighlightControl: Float = 0.50f,
    val hdrScapeColorPreservation: Float = 0.80f,
    // Processamento computacional / Super-Resolução
    val superResEnabled: Boolean = true,
    val extraResolutionMultiplier: Float = 1.0f,
    val burstFusionEnabled: Boolean = false,
    val adaptiveSharpeningEnabled: Boolean = true,
    val aiDenoisingEnabled: Boolean = true,
    val aiLowLightEnabled: Boolean = false,
    val lensCorrectionEnabled: Boolean = false,
    // Estilo fotográfico
    val photographicStyle: String = PhotographicStyle.NATURAL.name,
    val styleIntensity: Float = 1.0f
) {
    fun applyToAdvancedConfig(current: AdvancedCompPhotoConfig): AdvancedCompPhotoConfig {
        val style = PhotographicStyle.entries.firstOrNull {
            it.name.equals(photographicStyle, ignoreCase = true)
        } ?: current.photographicStyle

        return current.copy(
            aiSuperResEnabled = superResEnabled,
            extraResolutionMultiplier = extraResolutionMultiplier.coerceIn(1.0f, 4.0f),
            adaptiveSharpeningEnabled = adaptiveSharpeningEnabled,
            aiDenoisingEnabled = aiDenoisingEnabled,
            aiLowLightEnabled = aiLowLightEnabled,
            burstFusionEnabled = burstFusionEnabled,
            lensCorrectionEnabled = lensCorrectionEnabled,
            hdrScapeEnabled = hdrScapeEnabled,
            hdrScapeStrength = hdrScapeStrength.coerceIn(0f, 1f),
            hdrScapeDetail = hdrScapeDetail.coerceIn(0f, 1f),
            hdrScapeShadowRecovery = hdrScapeShadowRecovery.coerceIn(0f, 1f),
            hdrScapeHighlightControl = hdrScapeHighlightControl.coerceIn(0f, 1f),
            hdrScapeColorPreservation = hdrScapeColorPreservation.coerceIn(0f, 1f),
            photographicStyle = style,
            styleIntensity = styleIntensity.coerceIn(0f, 1.5f),
            xmlSystemEnabled = true,
            activeXmlProfileId = id
        )
    }

    fun applyToLibPatcher(base: LibPatcherConfig): LibPatcherConfig {
        return base.copy(
            enabled = true,
            gamma = gamma.coerceIn(0.65f, 1.6f),
            contrast = contrast.coerceIn(0.75f, 1.45f),
            exposureEv = exposureEv.coerceIn(-1.2f, 1.2f),
            sharpness = sharpness.coerceIn(0.0f, 1.0f),
            lumaNoiseReduction = noiseReduction.coerceIn(0.0f, 0.90f),
            chromaNoiseReduction = chromaNoiseReduction.coerceIn(0.0f, 1.0f),
            saturation = saturation.coerceIn(0.70f, 1.50f),
            shadows = shadows.coerceIn(0.0f, 0.65f),
            highlights = highlights.coerceIn(0.0f, 0.65f),
            awbWarmth = whiteBalanceWarmth.coerceIn(-0.08f, 0.08f),
            blackLevel = blackLevel.coerceIn(0.0f, 0.08f)
        )
    }

    companion object {
        const val CURRENT_SCHEMA_VERSION = 2
        const val ROOT_TAG = "CameraProcessingProfile"
        const val GCAM_ROOT_TAG = "map"
    }
}

object XmlProfileManager {

    private const val PROFILES_DIR = "xml_profiles"
    private const val DEFAULT_PROFILE_ID = "preset_equilibrado"

    private val SUPPORTED_NATIVE_TAGS = setOf(
        "noiseReduction", "chromaNoiseReduction", "sharpness", "saturation", "contrast",
        "gamma", "blackLevel", "shadows", "highlights", "whiteBalanceWarmth", "exposureEv",
        "hdrScapeEnabled", "hdrScapeStrength", "hdrScapeDetail", "hdrScapeShadowRecovery",
        "hdrScapeHighlightControl", "hdrScapeColorPreservation",
        "superResEnabled", "extraResolutionMultiplier", "burstFusionEnabled",
        "adaptiveSharpeningEnabled", "aiDenoisingEnabled", "aiLowLightEnabled",
        "lensCorrectionEnabled", "photographicStyle", "styleIntensity", "description"
    )

    private fun dir(context: Context): File {
        return File(context.filesDir, PROFILES_DIR).apply { mkdirs() }
    }

    fun defaultProfiles(): List<ProcessingXmlProfile> = listOf(
        ProcessingXmlProfile(
            id = DEFAULT_PROFILE_ID,
            name = "Padrão Equilibrado",
            isDefault = true,
            description = "Cores naturais, nitidez equilibrada e ruído controlado.",
            noiseReduction = 0.24f,
            chromaNoiseReduction = 0.48f,
            sharpness = 0.38f,
            saturation = 1.05f,
            contrast = 1.06f,
            shadows = 0.12f,
            highlights = 0.14f,
            hdrScapeEnabled = false,
            superResEnabled = true,
            extraResolutionMultiplier = 1.0f,
            burstFusionEnabled = false,
            adaptiveSharpeningEnabled = true,
            aiDenoisingEnabled = true
        ),
        ProcessingXmlProfile(
            id = "preset_hdr_scape",
            name = "HDR Scape (Snapseed)",
            isDefault = true,
            description = "Tone mapping local em Lab com mais profundidade, texturas e controle de altas luzes.",
            noiseReduction = 0.26f,
            chromaNoiseReduction = 0.55f,
            sharpness = 0.42f,
            saturation = 1.02f,
            contrast = 1.04f,
            shadows = 0.14f,
            highlights = 0.18f,
            hdrScapeEnabled = true,
            hdrScapeStrength = 0.62f,
            hdrScapeDetail = 0.56f,
            hdrScapeShadowRecovery = 0.60f,
            hdrScapeHighlightControl = 0.58f,
            hdrScapeColorPreservation = 0.85f,
            superResEnabled = true,
            burstFusionEnabled = true,
            adaptiveSharpeningEnabled = true,
            aiDenoisingEnabled = true
        ),
        ProcessingXmlProfile(
            id = "preset_detalhe_sr",
            name = "Detalhe & Super-Resolução",
            isDefault = true,
            description = "Prioriza micro-texturas, fusão multi-quadro e ampliação de alta precisão.",
            noiseReduction = 0.32f,
            chromaNoiseReduction = 0.52f,
            sharpness = 0.52f,
            saturation = 1.04f,
            contrast = 1.08f,
            hdrScapeEnabled = false,
            superResEnabled = true,
            extraResolutionMultiplier = 1.5f,
            burstFusionEnabled = true,
            adaptiveSharpeningEnabled = true,
            aiDenoisingEnabled = true
        ),
        ProcessingXmlProfile(
            id = "preset_noturno_limpo",
            name = "Baixa Luz / Noturno",
            isDefault = true,
            description = "Mais redução de ruído cromático, fusão temporal e recuperação suave de sombras.",
            noiseReduction = 0.58f,
            chromaNoiseReduction = 0.78f,
            sharpness = 0.30f,
            saturation = 0.98f,
            contrast = 1.05f,
            shadows = 0.22f,
            highlights = 0.16f,
            whiteBalanceWarmth = 0.008f,
            exposureEv = 0.10f,
            hdrScapeEnabled = true,
            hdrScapeStrength = 0.42f,
            hdrScapeDetail = 0.34f,
            hdrScapeShadowRecovery = 0.68f,
            hdrScapeHighlightControl = 0.45f,
            hdrScapeColorPreservation = 0.78f,
            superResEnabled = false,
            burstFusionEnabled = true,
            adaptiveSharpeningEnabled = true,
            aiDenoisingEnabled = true,
            aiLowLightEnabled = true
        )
    )

    fun listProfiles(context: Context): List<ProcessingXmlProfile> {
        val folder = dir(context)
        val loaded = folder.listFiles { f -> f.isFile && f.extension.equals("xml", ignoreCase = true) }
            ?.mapNotNull { file ->
                runCatching { parseAndValidateXml(file.readText(Charsets.UTF_8)).getOrNull() }.getOrNull()
            }
            .orEmpty()

        val defaults = defaultProfiles()
        if (loaded.isEmpty()) {
            defaults.forEach { saveProfile(context, it) }
            return defaults
        }

        // Garante que novos presets padrão (como HDR Scape) apareçam mesmo em instalações antigas
        val existingIds = loaded.map { it.id }.toSet()
        val missingDefaults = defaults.filter { it.id !in existingIds }
        if (missingDefaults.isNotEmpty()) {
            missingDefaults.forEach { saveProfile(context, it) }
        }
        return (loaded + missingDefaults).sortedWith(
            compareByDescending<ProcessingXmlProfile> { it.isDefault }
                .thenBy { it.name.lowercase(Locale.ROOT) }
        )
    }

    fun saveProfile(context: Context, profile: ProcessingXmlProfile): Boolean {
        return runCatching {
            val safeId = profile.id.replace(Regex("[^a-zA-Z0-9_-]"), "_")
            val file = File(dir(context), "$safeId.xml")
            file.writeText(serializeToXml(profile), Charsets.UTF_8)
            true
        }.getOrDefault(false)
    }

    fun duplicateProfile(context: Context, source: ProcessingXmlProfile): ProcessingXmlProfile {
        val copy = source.copy(
            id = UUID.randomUUID().toString(),
            name = "${source.name} (Cópia)",
            isDefault = false
        )
        saveProfile(context, copy)
        return copy
    }

    fun renameProfile(context: Context, profile: ProcessingXmlProfile, newName: String): ProcessingXmlProfile {
        val cleanName = newName.trim().ifEmpty { profile.name }
        val updated = profile.copy(name = cleanName)
        saveProfile(context, updated)
        return updated
    }

    fun deleteProfile(context: Context, profileId: String): Boolean {
        val safeId = profileId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val file = File(dir(context), "$safeId.xml")
        return file.exists() && file.delete()
    }

    fun restoreDefaultProfiles(context: Context): List<ProcessingXmlProfile> {
        val defaults = defaultProfiles()
        defaults.forEach { saveProfile(context, it) }
        return listProfiles(context)
    }

    fun defaultProfile(): ProcessingXmlProfile = defaultProfiles().first()

    fun createFromCurrent(
        name: String,
        adv: AdvancedCompPhotoConfig,
        lib: LibPatcherConfig,
        description: String = "Perfil salvo a partir das configurações atuais do LuminaCam."
    ): ProcessingXmlProfile {
        return ProcessingXmlProfile(
            name = name.trim().ifEmpty { "Perfil Personalizado" },
            version = ProcessingXmlProfile.CURRENT_SCHEMA_VERSION,
            isDefault = false,
            description = description,
            sourceFormat = "LuminaCam v2",
            noiseReduction = lib.lumaNoiseReduction,
            chromaNoiseReduction = lib.chromaNoiseReduction,
            sharpness = lib.sharpness,
            saturation = lib.saturation,
            contrast = lib.contrast,
            gamma = lib.gamma,
            blackLevel = lib.blackLevel,
            shadows = lib.shadows,
            highlights = lib.highlights,
            whiteBalanceWarmth = lib.awbWarmth,
            exposureEv = lib.exposureEv,
            hdrScapeEnabled = adv.hdrScapeEnabled,
            hdrScapeStrength = adv.hdrScapeStrength,
            hdrScapeDetail = adv.hdrScapeDetail,
            hdrScapeShadowRecovery = adv.hdrScapeShadowRecovery,
            hdrScapeHighlightControl = adv.hdrScapeHighlightControl,
            hdrScapeColorPreservation = adv.hdrScapeColorPreservation,
            superResEnabled = adv.aiSuperResEnabled,
            extraResolutionMultiplier = adv.extraResolutionMultiplier,
            burstFusionEnabled = adv.burstFusionEnabled,
            adaptiveSharpeningEnabled = adv.adaptiveSharpeningEnabled,
            aiDenoisingEnabled = adv.aiDenoisingEnabled,
            aiLowLightEnabled = adv.aiLowLightEnabled,
            lensCorrectionEnabled = adv.lensCorrectionEnabled,
            photographicStyle = adv.photographicStyle.name,
            styleIntensity = adv.styleIntensity
        )
    }

    /**
     * Serializa o perfil no formato XML documentado do LuminaCam v2.
     */
    fun serializeToXml(profile: ProcessingXmlProfile): String {
        val writer = StringWriter()
        val s = Xml.newSerializer()
        s.setOutput(writer)
        s.startDocument("UTF-8", true)
        s.text("\n")
        s.comment(" Perfil de processamento fotográfico do LuminaCam (schema v${profile.version}) ")
        s.text("\n")
        s.startTag("", ProcessingXmlProfile.ROOT_TAG)
        s.attribute("", "version", profile.version.toString())
        s.attribute("", "id", profile.id)
        s.attribute("", "name", profile.name)
        s.attribute("", "isDefault", profile.isDefault.toString())
        s.attribute("", "sourceFormat", profile.sourceFormat)

        fun tag(name: String, value: String) {
            s.text("\n    ")
            s.startTag("", name)
            s.text(value)
            s.endTag("", name)
        }

        if (profile.description.isNotBlank()) tag("description", profile.description)

        s.text("\n    ")
        s.comment(" Exposição, tom e cor (Lib Patcher) ")
        tag("exposureEv", fmt(profile.exposureEv))
        tag("gamma", fmt(profile.gamma))
        tag("contrast", fmt(profile.contrast))
        tag("saturation", fmt(profile.saturation))
        tag("shadows", fmt(profile.shadows))
        tag("highlights", fmt(profile.highlights))
        tag("blackLevel", fmt(profile.blackLevel))
        tag("whiteBalanceWarmth", fmt(profile.whiteBalanceWarmth))

        s.text("\n    ")
        s.comment(" Redução de ruído e nitidez ")
        tag("noiseReduction", fmt(profile.noiseReduction))
        tag("chromaNoiseReduction", fmt(profile.chromaNoiseReduction))
        tag("sharpness", fmt(profile.sharpness))

        s.text("\n    ")
        s.comment(" HDR Scape inspirado no Snapseed ")
        tag("hdrScapeEnabled", profile.hdrScapeEnabled.toString())
        tag("hdrScapeStrength", fmt(profile.hdrScapeStrength))
        tag("hdrScapeDetail", fmt(profile.hdrScapeDetail))
        tag("hdrScapeShadowRecovery", fmt(profile.hdrScapeShadowRecovery))
        tag("hdrScapeHighlightControl", fmt(profile.hdrScapeHighlightControl))
        tag("hdrScapeColorPreservation", fmt(profile.hdrScapeColorPreservation))

        s.text("\n    ")
        s.comment(" Fotografia computacional e Super-Resolução ")
        tag("superResEnabled", profile.superResEnabled.toString())
        tag("extraResolutionMultiplier", fmt(profile.extraResolutionMultiplier))
        tag("burstFusionEnabled", profile.burstFusionEnabled.toString())
        tag("adaptiveSharpeningEnabled", profile.adaptiveSharpeningEnabled.toString())
        tag("aiDenoisingEnabled", profile.aiDenoisingEnabled.toString())
        tag("aiLowLightEnabled", profile.aiLowLightEnabled.toString())
        tag("lensCorrectionEnabled", profile.lensCorrectionEnabled.toString())

        s.text("\n    ")
        s.comment(" Estilo fotográfico ")
        tag("photographicStyle", profile.photographicStyle)
        tag("styleIntensity", fmt(profile.styleIntensity))

        s.text("\n")
        s.endTag("", ProcessingXmlProfile.ROOT_TAG)
        s.endDocument()
        return writer.toString()
    }

    /**
     * Mantém compatibilidade com chamadas legadas que esperam Result<ProcessingXmlProfile>.
     */
    fun parseAndValidateXml(xmlText: String): Result<ProcessingXmlProfile> {
        return importXmlWithReport(xmlText).map { it.profile }
    }

    /**
     * Analisa, valida e gera um relatório transparente de compatibilidade para:
     * 1) Perfis nativos LuminaCam v1 / v2 (<CameraProcessingProfile>)
     * 2) XMLs de GCam / LMC / BSG / trCamera / AGC (<map>) com mapeamento de parâmetros compatíveis.
     * Nunca ignora tags desconhecidas silenciosamente.
     */
    fun importXmlWithReport(xmlText: String, fallbackName: String = "Perfil Importado"): Result<XmlImportReport> {
        return runCatching {
            val trimmed = xmlText.trim()
            if (trimmed.isEmpty()) error("O arquivo XML está vazio.")

            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(StringReader(trimmed))

            var rootTag: String? = null
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    rootTag = parser.name
                    break
                }
                event = parser.next()
            }

            when (rootTag) {
                ProcessingXmlProfile.ROOT_TAG -> parseNativeLuminaXml(trimmed, fallbackName)
                ProcessingXmlProfile.GCAM_ROOT_TAG -> parseGcamMapXml(trimmed, fallbackName)
                null -> error("Nenhuma tag XML encontrada. Verifique se o arquivo é um XML válido.")
                else -> error(
                    "Formato XML não reconhecido (<$rootTag>). " +
                        "Suportados: <${ProcessingXmlProfile.ROOT_TAG}> (LuminaCam) ou <map> (GCam/LMC/BSG/AGC)."
                )
            }
        }
    }

    private fun parseNativeLuminaXml(xmlText: String, fallbackName: String): XmlImportReport {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(StringReader(xmlText))

        var foundRoot = false
        var id = UUID.randomUUID().toString()
        var name = fallbackName
        var version = ProcessingXmlProfile.CURRENT_SCHEMA_VERSION
        var isDefault = false
        var sourceFormat = "LuminaCam v2"
        val values = linkedMapOf<String, String>()
        var currentTag: String? = null

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    if (!foundRoot) {
                        foundRoot = true
                        version = parser.getAttributeValue(null, "version")?.toIntOrNull() ?: 1
                        sourceFormat = parser.getAttributeValue(null, "sourceFormat")
                            ?.takeIf { it.isNotBlank() }
                            ?: "LuminaCam v$version"
                        id = parser.getAttributeValue(null, "id")?.takeIf { it.isNotBlank() } ?: id
                        name = parser.getAttributeValue(null, "name")?.takeIf { it.isNotBlank() } ?: name
                        isDefault = parser.getAttributeValue(null, "isDefault")?.toBooleanStrictOrNull() ?: false
                    } else {
                        currentTag = parser.name
                    }
                }
                XmlPullParser.TEXT -> {
                    val tag = currentTag
                    val txt = parser.text?.trim()
                    if (tag != null && !txt.isNullOrEmpty()) {
                        values[tag] = txt
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name == currentTag) currentTag = null
                }
            }
            event = parser.next()
        }

        if (version > ProcessingXmlProfile.CURRENT_SCHEMA_VERSION) {
            error("Versão de schema XML não suportada (v$version). Máxima suportada: v${ProcessingXmlProfile.CURRENT_SCHEMA_VERSION}.")
        }

        val mapped = mutableListOf<XmlParamMapping>()
        val unsupported = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        fun floatVal(key: String, default: Float, min: Float, max: Float, targetLabel: String): Float {
            val raw = values[key] ?: return default
            val parsed = raw.replace(',', '.').toFloatOrNull()
            if (parsed == null) {
                warnings.add("Valor inválido para '$key' ('$raw'); usado padrão $default.")
                return default
            }
            val clamped = parsed.coerceIn(min, max)
            if (clamped != parsed) {
                warnings.add("Valor de '$key' ($parsed) ajustado para o limite seguro ($clamped).")
            }
            mapped.add(XmlParamMapping(key, targetLabel, fmt(clamped)))
            return clamped
        }

        fun boolVal(key: String, default: Boolean, targetLabel: String): Boolean {
            val raw = values[key] ?: return default
            val parsed = parseFlexibleBool(raw)
            if (parsed == null) {
                warnings.add("Valor booleano inválido para '$key' ('$raw'); usado padrão $default.")
                return default
            }
            mapped.add(XmlParamMapping(key, targetLabel, if (parsed) "Ativado" else "Desativado"))
            return parsed
        }

        val profile = ProcessingXmlProfile(
            id = id,
            name = name,
            version = version,
            isDefault = isDefault,
            sourceFormat = sourceFormat,
            description = values["description"].orEmpty(),
            noiseReduction = floatVal("noiseReduction", 0.25f, 0f, 0.90f, "Redução de ruído (Luma)"),
            chromaNoiseReduction = floatVal("chromaNoiseReduction", 0.48f, 0f, 1.0f, "Redução de ruído (Croma)"),
            sharpness = floatVal("sharpness", 0.40f, 0f, 1.0f, "Nitidez"),
            saturation = floatVal("saturation", 1.05f, 0.70f, 1.50f, "Saturação"),
            contrast = floatVal("contrast", 1.06f, 0.75f, 1.45f, "Contraste"),
            gamma = floatVal("gamma", 1.0f, 0.65f, 1.60f, "Gamma"),
            blackLevel = floatVal("blackLevel", 0.01f, 0f, 0.08f, "Nível de preto"),
            shadows = floatVal("shadows", 0.12f, 0f, 0.65f, "Sombras"),
            highlights = floatVal("highlights", 0.14f, 0f, 0.65f, "Altas luzes"),
            whiteBalanceWarmth = floatVal("whiteBalanceWarmth", 0.0f, -0.08f, 0.08f, "Balanço de branco"),
            exposureEv = floatVal("exposureEv", 0.0f, -1.2f, 1.2f, "Exposição (EV)"),
            hdrScapeEnabled = boolVal("hdrScapeEnabled", false, "HDR Scape"),
            hdrScapeStrength = floatVal("hdrScapeStrength", 0.55f, 0f, 1f, "HDR Scape • Intensidade"),
            hdrScapeDetail = floatVal("hdrScapeDetail", 0.50f, 0f, 1f, "HDR Scape • Estrutura"),
            hdrScapeShadowRecovery = floatVal("hdrScapeShadowRecovery", 0.55f, 0f, 1f, "HDR Scape • Sombras"),
            hdrScapeHighlightControl = floatVal("hdrScapeHighlightControl", 0.50f, 0f, 1f, "HDR Scape • Altas luzes"),
            hdrScapeColorPreservation = floatVal("hdrScapeColorPreservation", 0.80f, 0f, 1f, "HDR Scape • Cor natural"),
            superResEnabled = boolVal("superResEnabled", true, "Super-Resolução"),
            extraResolutionMultiplier = floatVal("extraResolutionMultiplier", 1.0f, 1f, 4f, "Multiplicador SR"),
            burstFusionEnabled = boolVal("burstFusionEnabled", false, "Fusão multi-quadro"),
            adaptiveSharpeningEnabled = boolVal("adaptiveSharpeningEnabled", true, "Nitidez adaptativa"),
            aiDenoisingEnabled = boolVal("aiDenoisingEnabled", true, "Denoise"),
            aiLowLightEnabled = boolVal("aiLowLightEnabled", false, "Modo baixa luz"),
            lensCorrectionEnabled = boolVal("lensCorrectionEnabled", false, "Correção de lente"),
            photographicStyle = values["photographicStyle"]?.let { rawStyle ->
                val found = PhotographicStyle.entries.firstOrNull { it.name.equals(rawStyle, ignoreCase = true) }
                if (found != null) {
                    mapped.add(XmlParamMapping("photographicStyle", "Estilo fotográfico", found.label))
                    found.name
                } else {
                    warnings.add("Estilo '$rawStyle' não reconhecido; mantido Natural.")
                    PhotographicStyle.NATURAL.name
                }
            } ?: PhotographicStyle.NATURAL.name,
            styleIntensity = floatVal("styleIntensity", 1.0f, 0f, 1.5f, "Intensidade do estilo")
        )

        values.keys.forEach { key ->
            if (key !in SUPPORTED_NATIVE_TAGS) {
                unsupported.add(key)
            }
        }
        if (version == 1) {
            warnings.add("Perfil no formato legado LuminaCam v1 — compatível e atualizado automaticamente ao salvar.")
        }

        return XmlImportReport(
            profile = profile,
            sourceFormat = sourceFormat,
            appliedMappings = mapped,
            unsupportedParameters = unsupported,
            warnings = warnings
        )
    }

    /**
     * Interpretador inteligente de XMLs GCam / LMC / BSG / AGC / trCamera (<map>).
     * Lê pares name/value de <string>, <int>, <float>, <long>, <boolean> e mapeia somente
     * parâmetros que possuem equivalente real no pipeline do LuminaCam.
     */
    private fun parseGcamMapXml(xmlText: String, fallbackName: String): XmlImportReport {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(StringReader(xmlText))

        val entries = linkedMapOf<String, String>()
        var currentKey: String? = null
        var currentTagType: String? = null

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val tag = parser.name
                    if (tag in setOf("string", "int", "float", "long", "boolean")) {
                        val key = parser.getAttributeValue(null, "name")
                        val attrVal = parser.getAttributeValue(null, "value")
                        if (!key.isNullOrBlank()) {
                            if (attrVal != null) {
                                entries[key] = attrVal.trim()
                                currentKey = null
                            } else {
                                currentKey = key
                                currentTagType = tag
                            }
                        }
                    }
                }
                XmlPullParser.TEXT -> {
                    val key = currentKey
                    val txt = parser.text?.trim()
                    if (key != null && currentTagType == "string" && !txt.isNullOrEmpty()) {
                        entries[key] = txt
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name == currentTagType) {
                        currentKey = null
                        currentTagType = null
                    }
                }
            }
            event = parser.next()
        }

        if (entries.isEmpty()) {
            error("XML GCam (<map>) não contém nenhum parâmetro legível.")
        }

        val mapped = mutableListOf<XmlParamMapping>()
        val unsupported = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        var profile = ProcessingXmlProfile(
            name = fallbackName,
            version = ProcessingXmlProfile.CURRENT_SCHEMA_VERSION,
            isDefault = false,
            description = "Importado e mapeado de XML GCam/LMC/BSG (${entries.size} chaves lidas).",
            sourceFormat = "GCam / LMC / BSG (Mapeado)"
        )

        var sharpSet = false
        var lumaNrSet = false
        var chromaNrSet = false
        var satSet = false
        var contrastSet = false
        var expSet = false
        var shadowSet = false
        var highlightSet = false
        var warmthSet = false
        var hdrSet = false
        var srSet = false
        var gammaSet = false

        entries.forEach { (rawKey, rawVal) ->
            val k = rawKey.lowercase(Locale.ROOT)
            val num = rawVal.replace(',', '.').toFloatOrNull()
            val bool = parseFlexibleBool(rawVal)
            var matched = false

            when {
                !sharpSet && (k.contains("sharp") || k.contains("nitidez")) && !k.contains("pref_sharp_key") && num != null -> {
                    val v = normalizeUnit(num, typicalMax = 2.0f).coerceIn(0.0f, 1.0f)
                    profile = profile.copy(sharpness = v, adaptiveSharpeningEnabled = v > 0.10f)
                    mapped.add(XmlParamMapping(rawKey, "Nitidez", fmt(v)))
                    sharpSet = true; matched = true
                }
                !lumaNrSet && (k.contains("luma") && (k.contains("denoise") || k.contains("noise") || k.contains("nr") || k.contains("smooth"))) && num != null -> {
                    val v = normalizeUnit(num, typicalMax = 2.0f).coerceIn(0.0f, 0.90f)
                    profile = profile.copy(noiseReduction = v, aiDenoisingEnabled = v > 0.05f)
                    mapped.add(XmlParamMapping(rawKey, "Redução de ruído (Luma)", fmt(v)))
                    lumaNrSet = true; matched = true
                }
                !chromaNrSet && (k.contains("chroma") && (k.contains("denoise") || k.contains("noise") || k.contains("nr") || k.contains("smooth"))) && num != null -> {
                    val v = normalizeUnit(num, typicalMax = 2.0f).coerceIn(0.0f, 1.0f)
                    profile = profile.copy(chromaNoiseReduction = v, aiDenoisingEnabled = true)
                    mapped.add(XmlParamMapping(rawKey, "Redução de ruído (Croma)", fmt(v)))
                    chromaNrSet = true; matched = true
                }
                !satSet && (k.contains("satur") || k == "sat") && num != null -> {
                    val v = (if (num > 2.5f) num / 100f else num).coerceIn(0.70f, 1.50f)
                    profile = profile.copy(saturation = v)
                    mapped.add(XmlParamMapping(rawKey, "Saturação", fmt(v)))
                    satSet = true; matched = true
                }
                !contrastSet && k.contains("contrast") && num != null -> {
                    val v = (if (num > 2.5f) num / 100f else num).coerceIn(0.75f, 1.45f)
                    profile = profile.copy(contrast = v)
                    mapped.add(XmlParamMapping(rawKey, "Contraste", fmt(v)))
                    contrastSet = true; matched = true
                }
                !shadowSet && k.contains("shadow") && num != null -> {
                    val v = normalizeUnit(num, typicalMax = 1.0f).coerceIn(0.0f, 0.65f)
                    profile = profile.copy(shadows = v, hdrScapeShadowRecovery = v.coerceIn(0.2f, 0.9f))
                    mapped.add(XmlParamMapping(rawKey, "Recuperação de sombras", fmt(v)))
                    shadowSet = true; matched = true
                }
                !highlightSet && k.contains("highlight") && num != null -> {
                    val v = normalizeUnit(num, typicalMax = 1.0f).coerceIn(0.0f, 0.65f)
                    profile = profile.copy(highlights = v, hdrScapeHighlightControl = v.coerceIn(0.2f, 0.9f))
                    mapped.add(XmlParamMapping(rawKey, "Controle de altas luzes", fmt(v)))
                    highlightSet = true; matched = true
                }
                !expSet && (k.contains("exposure") || k.contains("expcomp") || k.contains("_ev")) && num != null -> {
                    val v = (if (kotlin.math.abs(num) > 2.0f) num / 10f else num).coerceIn(-1.2f, 1.2f)
                    profile = profile.copy(exposureEv = v)
                    mapped.add(XmlParamMapping(rawKey, "Exposição (EV)", fmt(v)))
                    expSet = true; matched = true
                }
                !warmthSet && (k.contains("awb") || k.contains("warm") || k.contains("cct") || k.contains("temp")) && num != null -> {
                    val v = when {
                        num > 1000f -> ((5500f - num) / 40000f).coerceIn(-0.08f, 0.08f)
                        else -> (num * 0.03f).coerceIn(-0.08f, 0.08f)
                    }
                    profile = profile.copy(whiteBalanceWarmth = v)
                    mapped.add(XmlParamMapping(rawKey, "Balanço de branco", fmt(v)))
                    warmthSet = true; matched = true
                }
                !gammaSet && k.contains("gamma") && num != null && num > 0f -> {
                    val v = num.coerceIn(0.65f, 1.60f)
                    profile = profile.copy(gamma = v)
                    mapped.add(XmlParamMapping(rawKey, "Gamma", fmt(v)))
                    gammaSet = true; matched = true
                }
                !hdrSet && (k.contains("hdr") && (k.contains("plus") || k.contains("net") || k.contains("scape") || k.contains("enable") || k.contains("effect"))) -> {
                    val enabled = bool ?: (num != null && num > 0f)
                    val str = if (num != null && num > 0f) normalizeUnit(num, 2.0f).coerceIn(0.25f, 0.90f) else 0.58f
                    profile = profile.copy(hdrScapeEnabled = enabled, hdrScapeStrength = str)
                    mapped.add(XmlParamMapping(rawKey, "HDR Scape", if (enabled) "Ativado (${fmt(str)})" else "Desativado"))
                    hdrSet = true; matched = true
                }
                !srSet && (k.contains("sabre") || k.contains("superres") || k.contains("super_res")) -> {
                    val enabled = bool ?: (num != null && num > 0f)
                    profile = profile.copy(superResEnabled = enabled, burstFusionEnabled = enabled)
                    mapped.add(XmlParamMapping(rawKey, "Super-Resolução / Fusão", if (enabled) "Ativado" else "Desativado"))
                    srSet = true; matched = true
                }
            }

            if (!matched) {
                unsupported.add(rawKey)
            }
        }

        if (mapped.isEmpty()) {
            error(
                "Este XML GCam/LMC contém ${entries.size} parâmetros, mas nenhum compatível " +
                    "com os controles fotográficos do LuminaCam foi identificado."
            )
        }

        warnings.add(
            "XML externo GCam/LMC detectado: ${mapped.size} parâmetros foram interpretados e mapeados " +
                "para o motor do LuminaCam; ${unsupported.size} chaves específicas da GCam não têm equivalente."
        )

        return XmlImportReport(
            profile = profile,
            sourceFormat = "GCam / LMC / BSG (Mapeado)",
            appliedMappings = mapped,
            unsupportedParameters = unsupported,
            warnings = warnings
        )
    }

    private fun normalizeUnit(v: Float, typicalMax: Float): Float {
        return when {
            v < 0f -> 0f
            v <= typicalMax -> v / typicalMax
            v <= 10f -> v / 10f
            v <= 100f -> v / 100f
            else -> 0.5f
        }
    }

    private fun parseFlexibleBool(raw: String): Boolean? {
        return when (raw.trim().lowercase(Locale.ROOT)) {
            "true", "1", "yes", "sim", "on" -> true
            "false", "0", "no", "nao", "não", "off" -> false
            else -> null
        }
    }

    private fun fmt(v: Float): String = String.format(Locale.US, "%.3f", v)
}
