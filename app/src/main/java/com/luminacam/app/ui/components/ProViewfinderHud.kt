package com.luminacam.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.luminacam.app.ui.theme.AccentBlue
import com.luminacam.app.ui.theme.AccentBlueLight
import com.luminacam.app.ui.theme.CameraBlueDark

data class ProTelemetry(
    val lumaHistogram: FloatArray = FloatArray(24),
    val highlightClipPercent: Float = 0f,
    val shadowClipPercent: Float = 0f,
    val sceneLabel: String = "",
    val focusPeakingActive: Boolean = false
) {
    override fun equals(other: Any?): Boolean = other is ProTelemetry &&
        highlightClipPercent == other.highlightClipPercent &&
        shadowClipPercent == other.shadowClipPercent &&
        sceneLabel == other.sceneLabel &&
        focusPeakingActive == other.focusPeakingActive

    override fun hashCode(): Int =
        (highlightClipPercent.hashCode() * 31 + shadowClipPercent.hashCode()) * 31 +
            focusPeakingActive.hashCode()
}

/**
 * Overlays profissionais discretos e leves para o visor (NÃO alteram a foto capturada):
 * - Focus Peaking sutil em azul-claro nas bordas do quadro
 * - Zebra Exposure diagonal sobre altas luzes próximas do estouro
 * - Chips técnicos compactos (MANUAL com ISO/obturador, LIMPEZA, HDR SCAPE, cena óptica)
 */
@Composable
fun ProViewfinderHud(
    showHistogram: Boolean = false,
    showZebraClipping: Boolean,
    showSceneBadge: Boolean,
    telemetry: ProTelemetry,
    showFocusPeaking: Boolean = false,
    hdrScapeActive: Boolean = false,
    aiCleanupActive: Boolean = false,
    smartRawActive: Boolean = false,
    hqRenderActive: Boolean = false,
    quickCaptureActive: Boolean = false,
    manualExposureActive: Boolean = false,
    manualReadoutLabel: String? = null,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier.fillMaxSize()) {
        // Zebra Exposure: listras diagonais sutis indicando regiões próximas de estourar altas luzes
        if (showZebraClipping && telemetry.highlightClipPercent > 6f) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val stripeGap = 14.dp.toPx()
                val alpha = ((telemetry.highlightClipPercent - 6f) / 38f).coerceIn(0.14f, 0.36f)
                val bandHeight = (size.height * 0.34f).coerceAtLeast(120f)
                var x = -bandHeight
                while (x < size.width) {
                    drawLine(
                        color = Color(0xFFFF5A5A).copy(alpha = alpha),
                        start = Offset(x, 0f),
                        end = Offset(x + bandHeight, bandHeight),
                        strokeWidth = 2.dp.toPx()
                    )
                    x += stripeGap
                }
            }
        }

        // Focus Peaking discreto nos cantos do quadro
        if (showFocusPeaking && telemetry.focusPeakingActive) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val pad = 18.dp.toPx()
                val len = 20.dp.toPx()
                val stroke = 2.dp.toPx()
                val peakColor = AccentBlueLight.copy(alpha = 0.72f)
                drawLine(peakColor, Offset(pad, pad), Offset(pad + len, pad), stroke)
                drawLine(peakColor, Offset(pad, pad), Offset(pad, pad + len), stroke)
                drawLine(peakColor, Offset(size.width - pad, pad), Offset(size.width - pad - len, pad), stroke)
                drawLine(peakColor, Offset(size.width - pad, pad), Offset(size.width - pad, pad + len), stroke)
                drawLine(peakColor, Offset(pad, size.height - pad), Offset(pad + len, size.height - pad), stroke)
                drawLine(peakColor, Offset(pad, size.height - pad), Offset(pad, size.height - pad - len), stroke)
                drawLine(peakColor, Offset(size.width - pad, size.height - pad), Offset(size.width - pad - len, size.height - pad), stroke)
                drawLine(peakColor, Offset(size.width - pad, size.height - pad), Offset(size.width - pad, size.height - pad - len), stroke)
            }
        }

        // Badges discretos e sem bordas no canto superior esquerdo
        if (hdrScapeActive || aiCleanupActive || smartRawActive || hqRenderActive || quickCaptureActive || manualExposureActive) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(10.dp)
            ) {
                if (manualExposureActive) {
                    HudBadge(
                        text = manualReadoutLabel?.takeIf { it.isNotBlank() } ?: "MANUAL",
                        textColor = Color(0xFFE5CF72),
                        bgColor = Color(0xFF1F1B0E).copy(alpha = 0.80f),
                        borderColor = Color.Transparent,
                        maxWidthChars = 30
                    )
                }
                if (smartRawActive) {
                    HudBadge(
                        text = "RAW",
                        textColor = Color(0xFFDDE5EB),
                        bgColor = Color(0xFF1D2328).copy(alpha = 0.78f),
                        borderColor = Color.Transparent
                    )
                }
                if (hqRenderActive) {
                    HudBadge(
                        text = "HQ",
                        textColor = Color(0xFFC8D6C6),
                        bgColor = Color(0xFF1C231D).copy(alpha = 0.78f),
                        borderColor = Color.Transparent
                    )
                }
                if (hdrScapeActive) {
                    HudBadge(
                        text = "HDR",
                        textColor = AccentBlueLight,
                        bgColor = CameraBlueDark.copy(alpha = 0.78f),
                        borderColor = Color.Transparent
                    )
                }
                if (quickCaptureActive) {
                    HudBadge(
                        text = "RÁPIDA",
                        textColor = Color(0xFFD4DCE2),
                        bgColor = Color(0xFF1A1E22).copy(alpha = 0.78f),
                        borderColor = Color.Transparent
                    )
                }
                if (aiCleanupActive) {
                    HudBadge(
                        text = "LIMPEZA",
                        textColor = Color(0xFFCFD8DF),
                        bgColor = Color(0xFF1A1F24).copy(alpha = 0.78f),
                        borderColor = Color.Transparent
                    )
                }
            }
        }

        // Telemetria no canto superior direito (Cena, PEAK, Zebra)
        Column(
            verticalArrangement = Arrangement.spacedBy(5.dp),
            horizontalAlignment = Alignment.End,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(10.dp)
        ) {
            if (showSceneBadge && telemetry.sceneLabel.isNotBlank()) {
                HudBadge(
                    text = telemetry.sceneLabel,
                    textColor = AccentBlueLight,
                    bgColor = Color.Black.copy(alpha = 0.58f),
                    borderColor = Color.White.copy(alpha = 0.10f)
                )
            }

            if (showFocusPeaking && telemetry.focusPeakingActive) {
                HudBadge(
                    text = "PEAK",
                    textColor = AccentBlue,
                    bgColor = Color.Black.copy(alpha = 0.58f),
                    borderColor = AccentBlue.copy(alpha = 0.40f)
                )
            }

            if (showZebraClipping && telemetry.highlightClipPercent > 6f) {
                HudBadge(
                    text = "Zebra ${telemetry.highlightClipPercent.toInt()}%",
                    textColor = Color(0xFFFF8A80),
                    bgColor = Color.Black.copy(alpha = 0.58f),
                    borderColor = Color(0xFFFF8A80).copy(alpha = 0.40f)
                )
            }
        }
    }
}

@Composable
private fun HudBadge(
    text: String,
    textColor: Color,
    bgColor: Color,
    borderColor: Color,
    maxWidthChars: Int = 24
) {
    val shown = if (text.length > maxWidthChars) text.take(maxWidthChars - 1) + "…" else text
    Text(
        text = shown,
        color = textColor,
        fontSize = 10.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.25.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(bgColor)
            .border(1.dp, borderColor, RoundedCornerShape(12.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp)
    )
}
