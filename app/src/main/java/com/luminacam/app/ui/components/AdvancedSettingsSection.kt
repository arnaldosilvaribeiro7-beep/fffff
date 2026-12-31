package com.luminacam.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.ColorLens
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.luminacam.app.camera.SensorCapabilities
import com.luminacam.app.processing.AdvancedCompPhotoConfig
import com.luminacam.app.processing.LibPatcherConfig
import com.luminacam.app.processing.PhotographicStyle
import com.luminacam.app.ui.theme.AccentBlue
import com.luminacam.app.ui.theme.AccentBlueLight
import com.luminacam.app.ui.theme.CameraSurface
import com.luminacam.app.ui.theme.CameraSurfaceElevated
import com.luminacam.app.ui.theme.TextPrimary
import com.luminacam.app.ui.theme.TextSecondary

@Composable
fun AdvancedCompPhotoSettingsSection(
    config: AdvancedCompPhotoConfig,
    libPatcher: LibPatcherConfig,
    sensorCaps: SensorCapabilities?,
    onUpdateConfig: (AdvancedCompPhotoConfig) -> Unit
) {
    var expandAi by remember { mutableStateOf(true) }
    var expandCompAssist by remember { mutableStateOf(false) }
    var expandCompPhoto by remember { mutableStateOf(false) }
    var expandStyles by remember { mutableStateOf(false) }
    var expandHud by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        // 1. Inteligência Artificial Local
        CategoryCard(
            title = "IA e modelos",
            icon = Icons.Rounded.AutoAwesome,
            expanded = expandAi,
            onToggle = { expandAi = !expandAi }
        ) {
            AdvSwitchRow(
                title = "Reconhecimento de cena",
                checked = config.aiSceneRecognitionEnabled,
                onCheckedChange = { onUpdateConfig(config.copy(aiSceneRecognitionEnabled = it)) }
            )
            AdvSwitchRow(
                title = "Segmentação de pessoa",
                checked = config.aiPortraitSegEnabled,
                onCheckedChange = { onUpdateConfig(config.copy(aiPortraitSegEnabled = it)) }
            )
            if (config.aiPortraitSegEnabled) {
                AdvSlider(
                    label = if (config.portraitBlurStrength <= 0.01f) "Desfoque do fundo (Off)" else "Desfoque do fundo",
                    value = config.portraitBlurStrength,
                    range = 0.0f..1.0f,
                    valueFormat = "%.2f",
                    onValueChange = { onUpdateConfig(config.copy(portraitBlurStrength = it)) }
                )
            }
            AdvSwitchRow(
                title = "Super-resolução de imagem",
                checked = config.aiSuperResEnabled,
                onCheckedChange = { onUpdateConfig(config.copy(aiSuperResEnabled = it)) }
            )
            AdvSwitchRow(
                title = "Redução de ruído neural",
                checked = config.aiDenoisingEnabled,
                onCheckedChange = { onUpdateConfig(config.copy(aiDenoisingEnabled = it)) }
            )
            AdvSwitchRow(
                title = "Melhoramento noturno",
                checked = config.aiLowLightEnabled,
                onCheckedChange = { onUpdateConfig(config.copy(aiLowLightEnabled = it)) }
            )

            // Gerenciador real de modelos: download HTTPS, SHA-256, progresso, cancelamento e exclusão
            AiModelManagerSection()
        }

        // 2. Assistente de Composição
        CategoryCard(
            title = "Assistente de Composição",
            icon = Icons.Rounded.CenterFocusStrong,
            expanded = expandCompAssist,
            onToggle = { expandCompAssist = !expandCompAssist }
        ) {
            AdvSwitchRow(
                title = "Ativar no visor",
                checked = config.compositionAssistantEnabled,
                onCheckedChange = { onUpdateConfig(config.copy(compositionAssistantEnabled = it)) }
            )
        }

        // 3. Fotografia Computacional
        CategoryCard(
            title = "Fotografia Computacional",
            icon = Icons.Rounded.PhotoCamera,
            expanded = expandCompPhoto,
            onToggle = { expandCompPhoto = !expandCompPhoto }
        ) {
            AdvSwitchRow(
                title = "Fusão multi-quadro",
                checked = config.burstFusionEnabled,
                onCheckedChange = { onUpdateConfig(config.copy(burstFusionEnabled = it)) }
            )
            AdvSwitchRow(
                title = "Nitidez adaptativa",
                checked = config.adaptiveSharpeningEnabled,
                onCheckedChange = { onUpdateConfig(config.copy(adaptiveSharpeningEnabled = it)) }
            )
            AdvSwitchRow(
                title = "Correção de lente",
                checked = config.lensCorrectionEnabled,
                onCheckedChange = { onUpdateConfig(config.copy(lensCorrectionEnabled = it)) }
            )
        }

        // 4. Qualidade de Imagem e Estilos
        CategoryCard(
            title = "Qualidade de Imagem e Estilos",
            icon = Icons.Rounded.ColorLens,
            expanded = expandStyles,
            onToggle = { expandStyles = !expandStyles }
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
            ) {
                PhotographicStyle.entries.forEach { style ->
                    val selected = config.photographicStyle == style
                    Text(
                        text = style.label,
                        color = if (selected) Color(0xFF061321) else TextPrimary,
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (selected) AccentBlue else CameraSurface)
                            .clickable { onUpdateConfig(config.copy(photographicStyle = style)) }
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }
            if (config.photographicStyle != PhotographicStyle.NATURAL) {
                AdvSlider(
                    label = "Intensidade",
                    value = config.styleIntensity,
                    range = 0.0f..1.5f,
                    valueFormat = "%.2f",
                    onValueChange = { onUpdateConfig(config.copy(styleIntensity = it)) }
                )
            }
        }

        // 5. Interface e Experiência
        CategoryCard(
            title = "Interface e Experiência",
            icon = Icons.Rounded.Visibility,
            expanded = expandHud,
            onToggle = { expandHud = !expandHud }
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            AdvSwitchRow(
                title = "Focus Peaking",
                checked = config.showFocusPeaking,
                onCheckedChange = { onUpdateConfig(config.copy(showFocusPeaking = it)) }
            )
            AdvSwitchRow(
                title = "Zebra de altas luzes",
                checked = config.showZebraClipping,
                onCheckedChange = { onUpdateConfig(config.copy(showZebraClipping = it)) }
            )
            }
        }
    }
}

@Composable
private fun CategoryCard(
    title: String,
    icon: ImageVector,
    expanded: Boolean,
    onToggle: () -> Unit,
    content: @Composable () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(CameraSurfaceElevated)
            .padding(14.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggle() }
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(imageVector = icon, contentDescription = null, tint = AccentBlue, modifier = Modifier.size(20.dp))
                Text(text = title, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = TextSecondary
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 10.dp)) {
                content()
            }
        }
    }
}

@Composable
private fun AdvSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = title,
            color = TextPrimary,
            fontSize = 13.sp,
            modifier = Modifier.weight(1f).padding(end = 8.dp)
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color(0xFF061321),
                checkedTrackColor = AccentBlue
            )
        )
    }
}

@Composable
private fun AdvSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    valueFormat: String,
    onValueChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(text = label, color = TextPrimary, fontSize = 12.sp)
            Text(text = String.format(valueFormat, value), color = AccentBlueLight, fontSize = 12.sp)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = AccentBlue,
                activeTrackColor = AccentBlue
            )
        )
    }
}
