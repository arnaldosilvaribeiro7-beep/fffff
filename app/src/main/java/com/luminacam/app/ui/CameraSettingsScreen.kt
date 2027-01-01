package com.luminacam.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.Deblur
import androidx.compose.material.icons.rounded.DeveloperBoard
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Exposure
import androidx.compose.material.icons.rounded.FilterDrama
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.HdrStrong
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.LensBlur
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PhotoSizeSelectLarge
import androidx.compose.material.icons.rounded.RawOn
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.ShutterSpeed
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.luminacam.app.camera.CameraHardwareFeedback
import com.luminacam.app.camera.CameraSettingsState
import com.luminacam.app.camera.FocusControlMode
import com.luminacam.app.camera.RootCameraStatus
import com.luminacam.app.camera.SensorCapabilities
import com.luminacam.app.camera.SmartRawCaptureEngine
import com.luminacam.app.camera.WhiteBalanceControlMode
import com.luminacam.app.model.AspectRatioMode
import com.luminacam.app.processing.AdvancedCompPhotoConfig
import com.luminacam.app.processing.HeifImageEncoder
import com.luminacam.app.processing.LibPatcherConfig
import com.luminacam.app.ui.components.SettingsGroupCard
import com.luminacam.app.ui.components.SettingsGroupDivider
import com.luminacam.app.ui.components.SettingsLeadingIcon
import com.luminacam.app.ui.components.SettingsSectionHeader
import com.luminacam.app.ui.components.SettingsSliderRow
import com.luminacam.app.ui.components.SettingsSwitchRow
import com.luminacam.app.ui.components.SettingsValueRow
import com.luminacam.app.ui.theme.AccentBlue
import com.luminacam.app.ui.theme.AccentBlueLight
import com.luminacam.app.ui.theme.CameraBlueDark
import com.luminacam.app.ui.theme.CameraSurface
import com.luminacam.app.ui.theme.CameraSurfaceElevated
import com.luminacam.app.ui.theme.TextPrimary
import com.luminacam.app.ui.theme.TextSecondary
import java.util.Locale
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

@Composable
fun CameraSettingsScreen(
    context: Context,
    config: AdvancedCompPhotoConfig,
    libPatcher: LibPatcherConfig,
    sensorCaps: SensorCapabilities?,
    cameraSettings: CameraSettingsState,
    hardwareFeedback: CameraHardwareFeedback,
    aspectRatio: AspectRatioMode = AspectRatioMode.RATIO_3_4,
    onSelectAspectRatio: (AspectRatioMode) -> Unit = {},
    isFrontCamera: Boolean = false,
    showGrid: Boolean = true,
    onToggleGrid: (Boolean) -> Unit = {},
    smartAntiBlurEnabled: Boolean = false,
    onToggleSmartAntiBlur: (Boolean) -> Unit = {},
    onExposureCompChange: (Float) -> Unit = {},
    onToggleManualExposure: (Boolean) -> Unit = {},
    onManualIsoChange: (Int) -> Unit = {},
    onManualShutterChange: (Float) -> Unit = {},
    onToggleAwbLock: (Boolean) -> Unit = {},
    onToggleFocusLock: (Boolean) -> Unit = {},
    rootCameraEnabled: Boolean = false,
    rootStatus: RootCameraStatus? = null,
    onToggleRootCamera: (Boolean) -> Unit = {},
    onUpdateConfig: (AdvancedCompPhotoConfig) -> Unit,
    onUpdateLibPatcher: (LibPatcherConfig) -> Unit,
    onResetLibPatcher: () -> Unit = {},
    onRestoreFactoryDefaults: () -> Unit = {},
    onDismiss: () -> Unit
) {
    var expandLibPatcher by remember { mutableStateOf(false) }
    var expandSensorDetails by remember { mutableStateOf(false) }
    val rawSupport = remember(isFrontCamera) {
        SmartRawCaptureEngine.inspectRawSupport(context, isFrontCamera)
    }
    val heifSupport = remember {
        HeifImageEncoder.inspectHeifSupport()
    }

    val isoMin = (sensorCaps?.isoRange?.lower ?: 100).coerceAtLeast(50).toFloat()
    val isoMax = (sensorCaps?.isoRange?.upper ?: 3200).coerceAtLeast(isoMin.toInt() + 100).toFloat()
    val shutterMinMs = ((sensorCaps?.exposureTimeRangeNs?.lower ?: 1_000_000L) / 1_000_000f).coerceAtLeast(0.5f)
    val shutterMaxMs = ((sensorCaps?.exposureTimeRangeNs?.upper ?: 500_000_000L) / 1_000_000f).coerceIn(10f, 1000f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(CameraSurface)
            .statusBarsPadding()
            .navigationBarsPadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp)
        ) {
            // Top bar Material 3
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("settings_back_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Voltar para câmera",
                        tint = TextPrimary
                    )
                }
                Spacer(modifier = Modifier.width(4.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Configurações",
                        color = TextPrimary,
                        fontSize = 21.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "LuminaCam • Sistema interno • Qualidade máxima",
                        color = TextSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("settings_done_button")
                ) {
                    Text(
                        text = "Concluir",
                        color = AccentBlue,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp
                    )
                }
            }

            // Conteúdo rolável organizado em seções
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
            ) {
                // Status rápido dos recursos ativos
                if (config.smartRawCaptureEnabled ||
                    config.highQualityRenderingEnabled ||
                    config.quickCaptureEnabled ||
                    config.aiCleanupEnabled ||
                    config.hdrScapeEnabled ||
                    config.burstFusionEnabled ||
                    cameraSettings.isManualExposure
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(bottom = 16.dp)
                    ) {
                        if (config.smartRawCaptureEnabled) {
                            ActiveStatusPill("Smart RAW")
                        }
                        if (config.highQualityRenderingEnabled) {
                            ActiveStatusPill("Renderização HQ")
                        }
                        if (config.quickCaptureEnabled) {
                            ActiveStatusPill("Captura rápida")
                        }
                        if (config.aiCleanupEnabled) {
                            ActiveStatusPill("Limpeza rápida (única)")
                        }
                        if (config.hdrScapeEnabled) {
                            ActiveStatusPill("HDR Scape ativo")
                        }
                        if (cameraSettings.isManualExposure) {
                            ActiveStatusPill("ISO/Obturador manual")
                        }
                        if (config.burstFusionEnabled && !config.aiCleanupEnabled && !config.smartRawCaptureEnabled && !config.quickCaptureEnabled) {
                            ActiveStatusPill("Fusão multi-quadro")
                        }
                    }
                }

                // 1. CAPTURA & ENQUADRAMENTO
                SettingsSectionHeader(
                    title = "Captura e enquadramento",
                    subtitle = "Controles essenciais para nitidez e composição"
                )
                SettingsGroupCard {
                    SettingsSwitchRow(
                        title = "Captura rápida",
                        subtitle = "Dispara na hora e processa em segundo plano, liberando o obturador",
                        icon = Icons.Rounded.Bolt,
                        checked = config.quickCaptureEnabled,
                        onCheckedChange = { onUpdateConfig(config.copy(quickCaptureEnabled = it)) }
                    )
                    SettingsGroupDivider()
                    SettingsSwitchRow(
                        title = "Captura inteligente",
                        subtitle = "Dispara 3 fotos e preserva automaticamente a mais nítida",
                        icon = Icons.Rounded.ShutterSpeed,
                        checked = smartAntiBlurEnabled,
                        onCheckedChange = onToggleSmartAntiBlur
                    )
                    SettingsGroupDivider()
                    SettingsSwitchRow(
                        title = "Grade de composição",
                        subtitle = "Exibe linhas da regra dos terços no visor",
                        icon = Icons.Rounded.GridOn,
                        checked = showGrid,
                        onCheckedChange = onToggleGrid
                    )
                    SettingsGroupDivider()
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            SettingsLeadingIcon(icon = Icons.Rounded.Crop)
                            Spacer(modifier = Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Proporção da imagem",
                                    color = TextPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = "Formato de enquadramento e salvamento",
                                    color = TextSecondary,
                                    fontSize = 12.sp
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            AspectRatioMode.entries.forEach { mode ->
                                val selected = mode == aspectRatio
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(if (selected) AccentBlue else CameraSurface)
                                        .clickable { onSelectAspectRatio(mode) }
                                ) {
                                    Text(
                                        text = mode.label,
                                        color = if (selected) Color(0xFF061321) else TextPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                    )
                                }
                            }
                        }
                    }
                    SettingsGroupDivider()
                    SettingsSwitchRow(
                        title = "Assistente de enquadramento",
                        subtitle = "Sugere posição ideal do assunto e zoom no visor",
                        icon = Icons.Rounded.CenterFocusStrong,
                        checked = config.compositionAssistantEnabled,
                        onCheckedChange = { onUpdateConfig(config.copy(compositionAssistantEnabled = it)) }
                    )
                }

                Spacer(modifier = Modifier.height(22.dp))

                // 2. EXPOSIÇÃO & CONTROLE MANUAL (FONTE ÚNICA DE VERDADE)
                SettingsSectionHeader(
                    title = "Exposição e controle manual",
                    subtitle = "Fonte única de estado sincronizada entre visor e captura final"
                )
                SettingsGroupCard {
                    val evDisplay = cameraSettings.requestedExposureCompNormalized * 2.0f
                    SettingsSliderRow(
                        title = "Compensação de exposição (EV)",
                        subtitle = if (cameraSettings.isManualExposure) {
                            "Pausado enquanto ISO e obturador manual estiverem ativos"
                        } else {
                            "Clareia ou escurece a cena antes da captura"
                        },
                        valueLabel = if (cameraSettings.isManualExposure) "Manual" else String.format(Locale.US, "%+.1f EV", evDisplay),
                        value = cameraSettings.requestedExposureCompNormalized,
                        valueRange = -1f..1f,
                        onValueChange = { if (!cameraSettings.isManualExposure) onExposureCompChange(it) }
                    )
                    SettingsGroupDivider()
                    SettingsSwitchRow(
                        title = "Modo manual (ISO e obturador)",
                        subtitle = sensorCaps?.manualExposureSupportHint
                            ?: "Inspecionando suporte Camera2 desta câmera...",
                        icon = Icons.Rounded.Exposure,
                        checked = cameraSettings.isManualExposure,
                        onCheckedChange = onToggleManualExposure
                    )
                    AnimatedVisibility(visible = cameraSettings.isManualExposure) {
                        Column(modifier = Modifier.background(CameraSurface.copy(alpha = 0.35f))) {
                            SettingsGroupDivider()
                            SettingsSliderRow(
                                title = "ISO solicitado",
                                subtitle = "Faixa real do sensor: ${isoMin.toInt()} – ${isoMax.toInt()}",
                                valueLabel = cameraSettings.requestedIso.toString(),
                                value = cameraSettings.requestedIso.toFloat().coerceIn(isoMin, isoMax),
                                valueRange = isoMin..isoMax,
                                onValueChange = { onManualIsoChange(it.roundToInt()) }
                            )
                            SettingsGroupDivider()
                            val safeMin = shutterMinMs.coerceAtLeast(0.1f)
                            val safeMax = shutterMaxMs.coerceAtLeast(safeMin + 0.5f)
                            val logMin = ln(safeMin.toDouble())
                            val logMax = ln(safeMax.toDouble())
                            val currentShutter = cameraSettings.requestedShutterMs.coerceIn(safeMin, safeMax)
                            val shutterSliderT = ((ln(currentShutter.toDouble()) - logMin) / (logMax - logMin))
                                .toFloat()
                                .coerceIn(0f, 1f)
                            SettingsSliderRow(
                                title = "Obturador solicitado",
                                subtitle = "Escala logarítmica (${String.format(Locale.US, "%.1f", safeMin)} – ${String.format(Locale.US, "%.0f", safeMax)} ms) • isolado do flash/EV",
                                valueLabel = String.format(Locale.US, "%.1f ms", currentShutter),
                                value = shutterSliderT,
                                valueRange = 0f..1f,
                                onValueChange = { t ->
                                    val ms = exp(logMin + t.toDouble() * (logMax - logMin)).toFloat()
                                    onManualShutterChange(ms.coerceIn(safeMin, safeMax))
                                }
                            )
                            SettingsGroupDivider()
                            Column(
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp)
                            ) {
                                Text(
                                    text = "Leitura real do sensor (Camera2)",
                                    color = AccentBlueLight,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                val acceptedIsoText = hardwareFeedback.acceptedIso?.toString() ?: "Aguardando..."
                                val acceptedShutterText = hardwareFeedback.acceptedShutterMs?.let {
                                    String.format(Locale.US, "%.2f ms", it)
                                } ?: "Aguardando..."
                                Text(
                                    text = "ISO aceito: $acceptedIsoText  •  Obturador aceito: $acceptedShutterText",
                                    color = TextPrimary,
                                    fontSize = 12.sp
                                )
                                Text(
                                    text = if (hardwareFeedback.isManualActiveOnSensor) {
                                        "Status do sensor: AE desligado (manual travado)"
                                    } else {
                                        "Status do sensor: exposição automática ativa"
                                    },
                                    color = if (hardwareFeedback.isManualActiveOnSensor) Color(0xFF81C784) else Color(0xFFFFB74D),
                                    fontSize = 11.sp
                                )
                                if (!hardwareFeedback.mismatchWarning.isNullOrBlank()) {
                                    Text(
                                        text = hardwareFeedback.mismatchWarning,
                                        color = Color(0xFFFF8A80),
                                        fontSize = 11.sp
                                    )
                                }
                            }
                        }
                    }
                    SettingsGroupDivider()
                    SettingsSwitchRow(
                        title = "Travar balanço de branco (AWB)",
                        subtitle = if (sensorCaps?.supportsAwbLock == true) {
                            "Impede mudanças automáticas de temperatura de cor"
                        } else {
                            "Não suportado por esta câmera (mantido em automático)"
                        },
                        icon = Icons.Rounded.WbSunny,
                        checked = cameraSettings.whiteBalanceMode == WhiteBalanceControlMode.LOCKED && sensorCaps?.supportsAwbLock == true,
                        onCheckedChange = { if (sensorCaps?.supportsAwbLock == true) onToggleAwbLock(it) }
                    )
                    SettingsGroupDivider()
                    SettingsSwitchRow(
                        title = "Travar foco atual",
                        subtitle = if (sensorCaps?.supportsManualFocus == true) {
                            "Mantém a distância focal fixa sem refocar sozinho"
                        } else {
                            "Lente com foco fixo ou AF contínuo obrigatório neste sensor"
                        },
                        icon = Icons.Rounded.CenterFocusStrong,
                        checked = cameraSettings.focusMode == FocusControlMode.MANUAL_LOCK && sensorCaps?.supportsManualFocus == true,
                        onCheckedChange = { if (sensorCaps?.supportsManualFocus == true) onToggleFocusLock(it) }
                    )
                }

                Spacer(modifier = Modifier.height(22.dp))

                // 3. CAPTURA RAW E RENDERIZAÇÃO HQ
                SettingsSectionHeader(
                    title = "Captura RAW e renderização HQ",
                    subtitle = "Fusão Bayer multi-quadro em memória constante e base fotográfica natural"
                )
                SettingsGroupCard {
                    SettingsSwitchRow(
                        title = "Captura Inteligente RAW",
                        subtitle = if (rawSupport.isSupported) {
                            "Fusão RAW_SENSOR real (${rawSupport.width}×${rawSupport.height}) em memória enxuta; salva só a foto final"
                        } else {
                            "Sensor atual: ${rawSupport.statusLabel} (usa captura compatível como fallback)"
                        },
                        icon = Icons.Rounded.RawOn,
                        checked = config.smartRawCaptureEnabled,
                        badge = if (rawSupport.isSupported) "RAW" else null,
                        onCheckedChange = { onUpdateConfig(config.copy(smartRawCaptureEnabled = it)) }
                    )
                    SettingsGroupDivider()
                    SettingsSwitchRow(
                        title = "Renderização Fotográfica de Alta Qualidade",
                        subtitle = "Base natural em CIE Lab float32 (sombras, altas luzes, ruído e microcontraste) pronta para edição",
                        icon = Icons.Rounded.HighQuality,
                        checked = config.highQualityRenderingEnabled,
                        badge = "HQ",
                        onCheckedChange = { onUpdateConfig(config.copy(highQualityRenderingEnabled = it)) }
                    )
                }

                Spacer(modifier = Modifier.height(22.dp))

                // 4. LIMPEZA RÁPIDA — CAPTURA ÚNICA (OPENCV LOCAL, SEM DOWNLOADS)
                SettingsSectionHeader(
                    title = "Limpeza rápida (captura única)",
                    subtitle = "Processamento óptico local em poucos segundos, sem modelos pesados"
                )
                SettingsGroupCard {
                    SettingsSwitchRow(
                        title = "Limpeza avançada rápida",
                        subtitle = "Usa 1 foto (OpenCV local). Nunca altera ISO/obturador nem força HDR ou rajada.",
                        icon = Icons.Rounded.AutoAwesome,
                        checked = config.aiCleanupEnabled,
                        badge = "RÁPIDA",
                        onCheckedChange = { onUpdateConfig(config.copy(aiCleanupEnabled = it)) }
                    )
                    AnimatedVisibility(visible = config.aiCleanupEnabled) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(CameraSurface.copy(alpha = 0.35f))
                                .padding(horizontal = 16.dp, vertical = 12.dp)
                        ) {
                            Text(
                                text = "Resolução de exportação",
                                color = TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                val origSelected = config.aiCleanupKeepOriginalResolution
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(if (origSelected) AccentBlue else CameraSurface)
                                        .clickable { onUpdateConfig(config.copy(aiCleanupKeepOriginalResolution = true)) }
                                        .padding(horizontal = 8.dp)
                                ) {
                                    Text(
                                        text = "Resolução original",
                                        color = if (origSelected) Color(0xFF061321) else TextPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = if (origSelected) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                val upSelected = !config.aiCleanupKeepOriginalResolution
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(if (upSelected) AccentBlue else CameraSurface)
                                        .clickable { onUpdateConfig(config.copy(aiCleanupKeepOriginalResolution = false)) }
                                        .padding(horizontal = 8.dp)
                                ) {
                                    Text(
                                        text = "Resolução ampliada",
                                        color = if (upSelected) Color(0xFF061321) else TextPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = if (upSelected) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Text(
                                text = if (config.aiCleanupKeepOriginalResolution) {
                                    "Fluxo rápido: 1 foto → remoção de hot-pixels → denoise YCrCb → microcontraste e nitidez seletiva → resolução nativa."
                                } else {
                                    "Fluxo rápido: 1 foto → limpeza óptica local → ampliação Lanczos-4 (1,5×, máx. 4608 px)."
                                },
                                color = TextSecondary,
                                fontSize = 11.sp
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(22.dp))

                // 3. HDR SCAPE & QUALIDADE DE IMAGEM
                SettingsSectionHeader(
                    title = "HDR Scape e qualidade",
                    subtitle = "Processamento em resolução máxima com prioridade para textura e detalhe"
                )
                SettingsGroupCard {
                    SettingsSwitchRow(
                        title = "HDR Scape",
                        subtitle = "Tone mapping local em CIE Lab inspirado no Snapseed HDR Scape",
                        icon = Icons.Rounded.HdrStrong,
                        checked = config.hdrScapeEnabled,
                        badge = "NOVO",
                        onCheckedChange = { onUpdateConfig(config.copy(hdrScapeEnabled = it)) }
                    )
                    AnimatedVisibility(visible = config.hdrScapeEnabled) {
                        Column(modifier = Modifier.background(CameraSurface.copy(alpha = 0.35f))) {
                            SettingsGroupDivider()
                            SettingsSliderRow(
                                title = "Força do HDR",
                                subtitle = "Intensidade geral do mapeamento tonal local",
                                valueLabel = "${(config.hdrScapeStrength * 100f).roundToInt()}%",
                                value = config.hdrScapeStrength,
                                valueRange = 0f..1f,
                                onValueChange = { onUpdateConfig(config.copy(hdrScapeStrength = it)) }
                            )
                            SettingsGroupDivider()
                            SettingsSliderRow(
                                title = "Estrutura e detalhes",
                                subtitle = "Realça microcontraste e texturas sem halos artificiais",
                                valueLabel = "${(config.hdrScapeDetail * 100f).roundToInt()}%",
                                value = config.hdrScapeDetail,
                                valueRange = 0f..1f,
                                onValueChange = { onUpdateConfig(config.copy(hdrScapeDetail = it)) }
                            )
                            SettingsGroupDivider()
                            SettingsSliderRow(
                                title = "Recuperação de sombras",
                                subtitle = "Revela detalhes ocultos em áreas escuras",
                                valueLabel = "${(config.hdrScapeShadowRecovery * 100f).roundToInt()}%",
                                value = config.hdrScapeShadowRecovery,
                                valueRange = 0f..1f,
                                onValueChange = { onUpdateConfig(config.copy(hdrScapeShadowRecovery = it)) }
                            )
                            SettingsGroupDivider()
                            SettingsSliderRow(
                                title = "Controle de altas luzes",
                                subtitle = "Preserva céu e reflexos sem estourar o branco",
                                valueLabel = "${(config.hdrScapeHighlightControl * 100f).roundToInt()}%",
                                value = config.hdrScapeHighlightControl,
                                valueRange = 0f..1f,
                                onValueChange = { onUpdateConfig(config.copy(hdrScapeHighlightControl = it)) }
                            )
                            SettingsGroupDivider()
                            SettingsSliderRow(
                                title = "Preservação de cores naturais",
                                subtitle = "Protege tons de pele e evita saturação exagerada",
                                valueLabel = "${(config.hdrScapeColorPreservation * 100f).roundToInt()}%",
                                value = config.hdrScapeColorPreservation,
                                valueRange = 0f..1f,
                                onValueChange = { onUpdateConfig(config.copy(hdrScapeColorPreservation = it)) }
                            )
                        }
                    }
                    SettingsGroupDivider()
                    SettingsSwitchRow(
                        title = "Fusão multi-quadro",
                        subtitle = "Alinhamento sub-pixel e anti-ghosting para reduzir ruído e aumentar nitidez",
                        icon = Icons.Rounded.Layers,
                        checked = config.burstFusionEnabled,
                        onCheckedChange = { onUpdateConfig(config.copy(burstFusionEnabled = it)) }
                    )
                    SettingsGroupDivider()
                    SettingsSwitchRow(
                        title = "Ampliação opcional (interpolação)",
                        subtitle = "Desativada por padrão para preservar a resolução nativa do sensor",
                        icon = Icons.Rounded.HighQuality,
                        checked = config.aiSuperResEnabled,
                        onCheckedChange = { onUpdateConfig(config.copy(aiSuperResEnabled = it)) }
                    )
                    AnimatedVisibility(visible = config.aiSuperResEnabled) {
                        Column {
                            SettingsGroupDivider()
                            SettingsSliderRow(
                                title = "Fator de interpolação (Lanczos-4)",
                                subtitle = "1.0x preserva resolução nativa; interpolação não cria detalhes reais (máx. 2.0x)",
                                valueLabel = String.format(Locale.US, "%.1fx", config.extraResolutionMultiplier.coerceIn(1.0f, 2.0f)),
                                value = config.extraResolutionMultiplier.coerceIn(1.0f, 2.0f),
                                valueRange = 1.0f..2.0f,
                                steps = 3,
                                onValueChange = {
                                    val snapped = ((it * 2f).roundToInt() / 2f).coerceIn(1.0f, 2.0f)
                                    onUpdateConfig(config.copy(extraResolutionMultiplier = snapped))
                                }
                            )
                        }
                    }
                    SettingsGroupDivider()
                    SettingsSwitchRow(
                        title = "Redução de ruído preservando textura",
                        subtitle = "Remove granulação cromática mantendo detalhes finos",
                        icon = Icons.Rounded.Deblur,
                        checked = config.aiDenoisingEnabled,
                        onCheckedChange = { onUpdateConfig(config.copy(aiDenoisingEnabled = it)) }
                    )
                    SettingsGroupDivider()
                    SettingsSwitchRow(
                        title = "Modo pouca luz",
                        subtitle = "Melhora exposição e limpeza em cenas noturnas e internas",
                        icon = Icons.Rounded.NightsStay,
                        checked = config.aiLowLightEnabled,
                        onCheckedChange = { onUpdateConfig(config.copy(aiLowLightEnabled = it)) }
                    )
                    SettingsGroupDivider()
                    SettingsSwitchRow(
                        title = "Nitidez adaptativa",
                        subtitle = "Realce inteligente com máscara de ruído para evitar grão",
                        icon = Icons.Rounded.AutoFixHigh,
                        checked = config.adaptiveSharpeningEnabled,
                        onCheckedChange = { onUpdateConfig(config.copy(adaptiveSharpeningEnabled = it)) }
                    )
                    SettingsGroupDivider()
                    SettingsSwitchRow(
                        title = "Correção de lente",
                        subtitle = "Compensa distorção óptica e vinheta nas bordas",
                        icon = Icons.Rounded.PhotoSizeSelectLarge,
                        checked = config.lensCorrectionEnabled,
                        onCheckedChange = { onUpdateConfig(config.copy(lensCorrectionEnabled = it)) }
                    )
                    SettingsGroupDivider()
                    SettingsSwitchRow(
                        title = "Otimização óptica de cena",
                        subtitle = "Ajustes sutis de cor e contraste baseados em luminância e cena",
                        icon = Icons.Rounded.FilterDrama,
                        checked = config.aiSceneRecognitionEnabled,
                        onCheckedChange = { onUpdateConfig(config.copy(aiSceneRecognitionEnabled = it)) }
                    )
                    SettingsGroupDivider()
                    SettingsSwitchRow(
                        title = "Desfoque óptico de retrato",
                        subtitle = "Aplica desfoque radial suave nas bordas (sem modelo externo)",
                        icon = Icons.Rounded.Person,
                        checked = config.aiPortraitSegEnabled,
                        onCheckedChange = { onUpdateConfig(config.copy(aiPortraitSegEnabled = it)) }
                    )
                    AnimatedVisibility(visible = config.aiPortraitSegEnabled) {
                        Column {
                            SettingsGroupDivider()
                            SettingsSliderRow(
                                title = "Intensidade do desfoque",
                                subtitle = "Suavização progressiva em torno do centro",
                                valueLabel = "${(config.portraitBlurStrength * 100f).roundToInt()}%",
                                value = config.portraitBlurStrength.coerceIn(0f, 1f),
                                valueRange = 0f..1f,
                                onValueChange = { onUpdateConfig(config.copy(portraitBlurStrength = it)) }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(22.dp))

                // 5. LIB PATCHER (AJUSTE FINO POR LENTE)
                SettingsSectionHeader(
                    title = "Lib Patcher",
                    subtitle = "Ajuste fino de curva tonal, ruído, nitidez e cor por câmera"
                )
                SettingsGroupCard {

                    // Cabeçalho expansível do Lib Patcher
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { expandLibPatcher = !expandLibPatcher }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SettingsLeadingIcon(icon = Icons.Rounded.Tune)
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Lib Patcher (${if (isFrontCamera) "Câmera frontal" else "Câmera traseira"})",
                                color = TextPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = if (libPatcher.enabled) "Ajustes manuais de curva, ruído e cor ativos" else "Desativado",
                                color = TextSecondary,
                                fontSize = 12.sp
                            )
                        }
                        Icon(
                            imageVector = if (expandLibPatcher) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = if (expandLibPatcher) "Recolher Lib Patcher" else "Expandir Lib Patcher",
                            tint = TextSecondary
                        )
                    }

                    AnimatedVisibility(visible = expandLibPatcher) {
                        Column(modifier = Modifier.background(CameraSurface.copy(alpha = 0.35f))) {
                            SettingsGroupDivider()
                            SettingsSwitchRow(
                                title = "Ativar Lib Patcher",
                                subtitle = "Perfil salvo separadamente para esta lente",
                                checked = libPatcher.enabled,
                                onCheckedChange = { onUpdateLibPatcher(libPatcher.copy(enabled = it)) }
                            )
                            SettingsGroupDivider()
                            SettingsSliderRow(
                                title = "Gamma",
                                valueLabel = String.format(Locale.US, "%.2f", libPatcher.gamma),
                                value = libPatcher.gamma,
                                valueRange = 0.70f..1.40f,
                                onValueChange = { onUpdateLibPatcher(libPatcher.copy(gamma = it)) }
                            )
                            SettingsGroupDivider()
                            SettingsSliderRow(
                                title = "Contraste",
                                valueLabel = String.format(Locale.US, "%.2f", libPatcher.contrast),
                                value = libPatcher.contrast,
                                valueRange = 0.75f..1.45f,
                                onValueChange = { onUpdateLibPatcher(libPatcher.copy(contrast = it)) }
                            )
                            SettingsGroupDivider()
                            SettingsSliderRow(
                                title = "Exposição (pós-processamento)",
                                valueLabel = String.format(Locale.US, "%+.2f EV", libPatcher.exposureEv),
                                value = libPatcher.exposureEv,
                                valueRange = -1.0f..1.0f,
                                onValueChange = { onUpdateLibPatcher(libPatcher.copy(exposureEv = it)) }
                            )
                            SettingsGroupDivider()
                            SettingsSliderRow(
                                title = "Nitidez",
                                valueLabel = String.format(Locale.US, "%.2f", libPatcher.sharpness),
                                value = libPatcher.sharpness,
                                valueRange = 0f..1.2f,
                                onValueChange = { onUpdateLibPatcher(libPatcher.copy(sharpness = it)) }
                            )
                            SettingsGroupDivider()
                            SettingsSliderRow(
                                title = "Redução de ruído (luma)",
                                valueLabel = String.format(Locale.US, "%.2f", libPatcher.lumaNoiseReduction),
                                value = libPatcher.lumaNoiseReduction,
                                valueRange = 0f..1f,
                                onValueChange = { onUpdateLibPatcher(libPatcher.copy(lumaNoiseReduction = it)) }
                            )
                            SettingsGroupDivider()
                            SettingsSliderRow(
                                title = "Redução de ruído (croma)",
                                valueLabel = String.format(Locale.US, "%.2f", libPatcher.chromaNoiseReduction),
                                value = libPatcher.chromaNoiseReduction,
                                valueRange = 0f..1f,
                                onValueChange = { onUpdateLibPatcher(libPatcher.copy(chromaNoiseReduction = it)) }
                            )
                            SettingsGroupDivider()
                            SettingsSliderRow(
                                title = "Saturação",
                                valueLabel = String.format(Locale.US, "%.2f", libPatcher.saturation),
                                value = libPatcher.saturation,
                                valueRange = 0.60f..1.50f,
                                onValueChange = { onUpdateLibPatcher(libPatcher.copy(saturation = it)) }
                            )
                            SettingsGroupDivider()
                            SettingsSliderRow(
                                title = "Sombras",
                                valueLabel = String.format(Locale.US, "%.2f", libPatcher.shadows),
                                value = libPatcher.shadows,
                                valueRange = 0f..0.60f,
                                onValueChange = { onUpdateLibPatcher(libPatcher.copy(shadows = it)) }
                            )
                            SettingsGroupDivider()
                            SettingsSliderRow(
                                title = "Altas luzes",
                                valueLabel = String.format(Locale.US, "%.2f", libPatcher.highlights),
                                value = libPatcher.highlights,
                                valueRange = 0f..0.60f,
                                onValueChange = { onUpdateLibPatcher(libPatcher.copy(highlights = it)) }
                            )
                            SettingsGroupDivider()
                            SettingsSliderRow(
                                title = "Balanço de branco (AWB)",
                                valueLabel = String.format(Locale.US, "%+.3f", libPatcher.awbWarmth),
                                value = libPatcher.awbWarmth,
                                valueRange = -0.15f..0.15f,
                                onValueChange = { onUpdateLibPatcher(libPatcher.copy(awbWarmth = it)) }
                            )
                            SettingsGroupDivider()
                            SettingsSliderRow(
                                title = "Nível de preto",
                                valueLabel = String.format(Locale.US, "%.3f", libPatcher.blackLevel),
                                value = libPatcher.blackLevel,
                                valueRange = 0f..0.08f,
                                onValueChange = { onUpdateLibPatcher(libPatcher.copy(blackLevel = it)) }
                            )
                            SettingsGroupDivider()
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp)
                            ) {
                                OutlinedButton(
                                    onClick = onResetLibPatcher,
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Restore,
                                        contentDescription = null,
                                        tint = AccentBlue,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "Restaurar Lib Patcher desta câmera",
                                        color = AccentBlue,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(22.dp))

                // 5. VISOR & ASSISTÊNCIAS PROFISSIONAIS
                SettingsSectionHeader(
                    title = "Visor e assistências",
                    subtitle = "Indicadores em tempo real (não alteram o arquivo salvo)"
                )
                SettingsGroupCard {
                    SettingsSwitchRow(
                        title = "Focus peaking",
                        subtitle = "Realce visual discreto para conferência de foco",
                        icon = Icons.Rounded.LensBlur,
                        checked = config.showFocusPeaking,
                        onCheckedChange = { onUpdateConfig(config.copy(showFocusPeaking = it)) }
                    )
                    SettingsGroupDivider()
                    SettingsSwitchRow(
                        title = "Zebra de altas luzes",
                        subtitle = "Aviso diagonal em áreas próximas de estourar exposição",
                        icon = Icons.Rounded.WbSunny,
                        checked = config.showZebraClipping,
                        onCheckedChange = { onUpdateConfig(config.copy(showZebraClipping = it)) }
                    )
                }

                Spacer(modifier = Modifier.height(22.dp))

                // 6. SISTEMA, HARDWARE & SOBRE
                SettingsSectionHeader(
                    title = "Sistema e hardware",
                    subtitle = "Diagnóstico do sensor, saída HEIF/HEIC e ajustes avançados"
                )
                SettingsGroupCard {
                    SettingsValueRow(
                        title = "Estabilização",
                        subtitle = "Controlada automaticamente pelo hardware",
                        icon = Icons.Rounded.BlurOn,
                        value = if (sensorCaps?.supportsOis == true) "Ótica (OIS)" else "Eletrônica (EIS)"
                    )
                    SettingsGroupDivider()
                    SettingsValueRow(
                        title = "Formato de saída",
                        subtitle = "Codificação HEIF/HEIC real (.heic, sem JPEG intermediário)",
                        icon = Icons.Rounded.HighQuality,
                        value = if (heifSupport.isSupported) "HEIC (${heifSupport.maxQuality}%)" else "HEIC indisponível",
                        valueColor = if (heifSupport.isSupported) AccentBlueLight else Color(0xFFFF8A80)
                    )
                    SettingsGroupDivider()
                    SettingsValueRow(
                        title = "Modo de captura CameraX",
                        subtitle = "Prioriza qualidade óptica sobre velocidade de disparo",
                        icon = Icons.Rounded.AutoAwesome,
                        value = "Qualidade Máxima",
                        valueColor = AccentBlueLight
                    )
                    SettingsGroupDivider()
                    SettingsSwitchRow(
                        title = "Suporte Root / HAL3 (Magisk)",
                        subtitle = rootStatus?.statusMessage
                            ?: "Opcional: requer permissão su para ajustes HAL3 avançados",
                        icon = Icons.Rounded.VerifiedUser,
                        checked = rootCameraEnabled,
                        onCheckedChange = onToggleRootCamera
                    )
                    SettingsGroupDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { expandSensorDetails = !expandSensorDetails }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SettingsLeadingIcon(icon = Icons.Rounded.DeveloperBoard)
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Diagnóstico do sensor",
                                color = TextPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = if (isFrontCamera) "Câmera frontal" else "Câmera traseira",
                                color = TextSecondary,
                                fontSize = 12.sp
                            )
                        }
                        Icon(
                            imageVector = if (expandSensorDetails) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = "Expandir diagnóstico do sensor",
                            tint = TextSecondary
                        )
                    }
                    AnimatedVisibility(visible = expandSensorDetails) {
                        Column(modifier = Modifier.background(CameraSurface.copy(alpha = 0.35f))) {
                            SettingsGroupDivider()
                            SettingsValueRow(
                                title = "Faixa ISO",
                                value = sensorCaps?.isoRange?.let { "${it.lower} – ${it.upper}" } ?: "Indisponível"
                            )
                            SettingsGroupDivider()
                            SettingsValueRow(
                                title = "Faixa do obturador",
                                value = sensorCaps?.exposureTimeRangeNs?.let {
                                    String.format(
                                        Locale.US,
                                        "%.2f – %.0f ms",
                                        it.lower / 1_000_000f,
                                        it.upper / 1_000_000f
                                    )
                                } ?: "Indisponível"
                            )
                            SettingsGroupDivider()
                            SettingsValueRow(
                                title = "Sensor manual / AE_MODE_OFF",
                                value = if (sensorCaps?.isFullManualExposureSupported == true) "Completo" else "Limitado"
                            )
                            SettingsGroupDivider()
                            SettingsValueRow(
                                title = "Nível de hardware Camera2",
                                value = sensorCaps?.hardwareLevelLabel ?: "—"
                            )
                            SettingsGroupDivider()
                            SettingsValueRow(
                                title = "Suporte RAW_SENSOR",
                                value = if (rawSupport.isSupported) {
                                    "${rawSupport.width}×${rawSupport.height} (ID ${rawSupport.cameraId ?: "?"})"
                                } else {
                                    rawSupport.statusLabel
                                }
                            )
                            if (rawSupport.discoveredRawIds.isNotEmpty() || sensorCaps?.physicalRawIds?.isNotEmpty() == true) {
                                SettingsGroupDivider()
                                val idsList = (rawSupport.discoveredRawIds + (sensorCaps?.physicalRawIds ?: emptyList())).distinct()
                                SettingsValueRow(
                                    title = "IDs RAW detectados",
                                    value = idsList.joinToString(", ")
                                )
                            }
                            SettingsGroupDivider()
                            SettingsValueRow(
                                title = "Codificador HEIF/HEIC",
                                value = heifSupport.preferredEncoderName ?: "Indisponível"
                            )
                            SettingsGroupDivider()
                            SettingsValueRow(
                                title = "Perfil HEIF",
                                value = buildString {
                                    append(if (heifSupport.hasHardwareHeic || heifSupport.hasHardwareHevc) "Hardware" else "Software")
                                    if (heifSupport.supportsMain10Profile) append(" • Main10 disp.") else append(" • 8-bit")
                                }
                            )
                            SettingsGroupDivider()
                            SettingsValueRow(
                                title = "Motor de processamento",
                                icon = Icons.Rounded.Memory,
                                value = "OpenCV 4.9.0 (local, determinístico)"
                            )
                        }
                    }
                    SettingsGroupDivider()
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                    ) {
                        OutlinedButton(
                            onClick = onRestoreFactoryDefaults,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Restore,
                                contentDescription = null,
                                tint = AccentBlue,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Restaurar configurações padrão",
                                color = AccentBlue,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Link discreto no canto inferior esquerdo
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 4.dp, bottom = 20.dp),
                    horizontalArrangement = Arrangement.Start
                ) {
                    Text(
                        text = "@marcos.venicios.0017",
                        color = TextSecondary.copy(alpha = 0.72f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Normal,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                runCatching {
                                    val intent = Intent(
                                        Intent.ACTION_VIEW,
                                        Uri.parse("https://www.instagram.com/marcos.venicios.0017/")
                                    )
                                    context.startActivity(intent)
                                }.onFailure {
                                    Toast.makeText(
                                        context,
                                        "Não foi possível abrir o Instagram",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                            .padding(horizontal = 6.dp, vertical = 10.dp)
                            .testTag("instagram_credit_link")
                    )
                }
            }
        }
    }
}

@Composable
private fun ActiveStatusPill(label: String) {
    Text(
        text = label,
        color = AccentBlueLight,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .clip(CircleShape)
            .background(CameraBlueDark.copy(alpha = 0.85f))
            .padding(horizontal = 12.dp, vertical = 6.dp)
    )
}
