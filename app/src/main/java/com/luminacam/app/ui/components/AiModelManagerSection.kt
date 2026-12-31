package com.luminacam.app.ui.components

import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.luminacam.app.ai.DownloadProgress
import com.luminacam.app.ai.ModelDownloadManager
import com.luminacam.app.ai.ModelDownloadResult
import com.luminacam.app.ai.ModelInstallState
import com.luminacam.app.ai.NeuralModelManager
import com.luminacam.app.ai.NeuralModelSpec
import com.luminacam.app.ui.theme.AccentBlue
import com.luminacam.app.ui.theme.AccentBlueLight
import com.luminacam.app.ui.theme.CameraBlueDark
import com.luminacam.app.ui.theme.CameraSurface
import com.luminacam.app.ui.theme.TextPrimary
import com.luminacam.app.ui.theme.TextSecondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val PREFS_AI = "ai_prefs"
private const val KEY_AUTO_DOWNLOAD = "ai_auto_download"
private const val KEY_WIFI_ONLY = "ai_wifi_only"

/**
 * Painel real e independente dos modelos neurais ONNX do LuminaCam:
 * - Real-ESRGAN-x4plus (Super-Resolução 4x — preservado e executado primeiro)
 * - NAFNet-SIDD-width32 (Restauração e redução de ruído — pacote oficial darktable-ai .dtmodel)
 * Nunca exibe um modelo como instalado ou ativo sem arquivo íntegro verificado localmente.
 */
@Composable
fun AiModelManagerSection(
    modifier: Modifier = Modifier,
    onModelStateChanged: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var statuses by remember { mutableStateOf(NeuralModelManager.inspectModels(context)) }
    val activeProgress = remember { mutableStateMapOf<String, DownloadProgress>() }
    val lastErrors = remember { mutableStateMapOf<String, String>() }
    val verifyingModels = remember { mutableStateMapOf<String, Boolean>() }

    val prefs = remember { context.getSharedPreferences(PREFS_AI, Context.MODE_PRIVATE) }
    var autoDownload by remember { mutableStateOf(prefs.getBoolean(KEY_AUTO_DOWNLOAD, false)) }
    var wifiOnly by remember { mutableStateOf(prefs.getBoolean(KEY_WIFI_ONLY, true)) }

    fun refresh() {
        statuses = NeuralModelManager.inspectModels(context)
        onModelStateChanged()
    }

    fun launchManualDownload(spec: NeuralModelSpec, overrideWifi: Boolean = false) {
        lastErrors.remove(spec.id)
        activeProgress[spec.id] = DownloadProgress(
            specId = spec.id,
            bytesDownloaded = 0L,
            totalBytes = spec.expectedBytes ?: -1L,
            fraction = -1f,
            statusText = "Conectando ao servidor HTTPS..."
        )
        scope.launch {
            val result = ModelDownloadManager.downloadModel(
                context = context,
                spec = spec,
                onProgress = { p -> activeProgress[spec.id] = p },
                requireWifi = wifiOnly && !overrideWifi
            )
            activeProgress.remove(spec.id)
            when (result) {
                is ModelDownloadResult.Success -> {
                    lastErrors.remove(spec.id)
                    Toast.makeText(
                        context,
                        "${spec.displayName} baixado e verificado no ONNX Runtime!",
                        Toast.LENGTH_LONG
                    ).show()
                }
                is ModelDownloadResult.Cancelled -> {
                    lastErrors[spec.id] = "Download cancelado pelo usuário. Você pode retomar quando quiser."
                }
                is ModelDownloadResult.WifiRequired -> {
                    lastErrors[spec.id] = "WIFI_REQUIRED"
                }
                is ModelDownloadResult.Failed -> {
                    lastErrors[spec.id] = result.reason
                }
            }
            refresh()
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = modifier.fillMaxWidth()) {
        // Card exclusivo do modelo Real-ESRGAN-x4plus
        statuses.forEach { st ->
            val spec = st.spec
            val progress = activeProgress[spec.id]
            val errorMsg = lastErrors[spec.id]
            val isDownloading = progress != null
            val isVerifyingThis = verifyingModels[spec.id] == true

            val (badgeColor, badgeBg, badgeText) = when {
                isDownloading -> Triple(AccentBlueLight, CameraBlueDark, "Baixando")
                isVerifyingThis -> Triple(AccentBlueLight, CameraBlueDark, "Verificando")
                st.installState == ModelInstallState.INSTALLED_READY -> Triple(Color(0xFF81C784), Color(0x224CAF50), "Instalado")
                st.installState == ModelInstallState.CORRUPTED -> Triple(Color(0xFFFF8A80), Color(0x22F44336), "Corrompido")
                st.installState == ModelInstallState.INCOMPATIBLE -> Triple(Color(0xFFFFB74D), Color(0x22FF9800), "Incompatível")
                else -> Triple(TextSecondary, Color.White.copy(alpha = 0.08f), "Não instalado")
            }

            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(CameraSurface)
                    .padding(14.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(42.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (st.installState == ModelInstallState.INSTALLED_READY) Color(0x224CAF50) else CameraBlueDark)
                    ) {
                        Icon(
                            imageVector = if (st.installState == ModelInstallState.INSTALLED_READY) {
                                Icons.Rounded.CheckCircle
                            } else {
                                Icons.Rounded.AutoAwesome
                            },
                            contentDescription = null,
                            tint = if (st.installState == ModelInstallState.INSTALLED_READY) Color(0xFF81C784) else AccentBlue,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = spec.displayName,
                            color = TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "${spec.shortRole} • ${spec.runtime.label}",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(badgeBg)
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = badgeText,
                            color = badgeColor,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                Text(
                    text = "${spec.versionLabel} • Tamanho: ${if (st.fileSizeBytes > 0L) formatMb(st.fileSizeBytes) else spec.approxSizeLabel} • ${spec.license}",
                    color = TextSecondary,
                    fontSize = 11.sp
                )

                Text(
                    text = st.sourceLocation,
                    color = if (st.installState == ModelInstallState.INSTALLED_READY) Color(0xFFA5D6A7) else TextSecondary,
                    fontSize = 11.sp
                )

                if (st.computedSha256Prefix.isNotEmpty() || st.runtimeInputInfo.isNotEmpty()) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color.White.copy(alpha = 0.04f))
                            .padding(horizontal = 10.dp, vertical = 7.dp)
                    ) {
                        if (st.runtimeInputInfo.isNotEmpty()) {
                            Text(
                                text = st.runtimeInputInfo,
                                color = AccentBlueLight,
                                fontSize = 10.sp
                            )
                        }
                        if (st.computedSha256Prefix.isNotEmpty()) {
                            Text(
                                text = "SHA-256: ${st.computedSha256Prefix}…",
                                color = TextSecondary,
                                fontSize = 10.sp
                            )
                        }
                    }
                }

                // Progresso real do download
                AnimatedVisibility(visible = progress != null) {
                    if (progress != null) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (progress.fraction >= 0f) {
                                LinearProgressIndicator(
                                    progress = { progress.fraction },
                                    color = AccentBlue,
                                    trackColor = CameraBlueDark,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .clip(CircleShape)
                                )
                                Row(
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = progress.statusText,
                                        color = AccentBlueLight,
                                        fontSize = 11.sp
                                    )
                                    Text(
                                        text = "${(progress.fraction * 100).toInt()}% • ${formatMb(progress.bytesDownloaded)} / ${formatMb(progress.totalBytes)}",
                                        color = TextPrimary,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            } else {
                                LinearProgressIndicator(
                                    color = AccentBlue,
                                    trackColor = CameraBlueDark,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .clip(CircleShape)
                                )
                                Text(
                                    text = "${progress.statusText} (${formatMb(progress.bytesDownloaded)})",
                                    color = AccentBlueLight,
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }
                }

                // Mensagem clara de erro ou aviso Wi-Fi com ação imediata
                AnimatedVisibility(visible = !errorMsg.isNullOrBlank() && !isDownloading) {
                    if (errorMsg == "WIFI_REQUIRED") {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0x22FF9800))
                                .padding(10.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Wifi,
                                    contentDescription = null,
                                    tint = Color(0xFFFFB74D),
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "Você está em rede móvel. A opção 'Somente por Wi-Fi' está ativa.",
                                    color = Color(0xFFFFE0B2),
                                    fontSize = 11.sp,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            TextButton(
                                onClick = { launchManualDownload(spec, overrideWifi = true) },
                                modifier = Modifier.align(Alignment.End)
                            ) {
                                Text("Baixar mesmo assim (${spec.approxSizeLabel})", color = AccentBlueLight, fontSize = 12.sp)
                            }
                        }
                    } else if (!errorMsg.isNullOrBlank()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0x22F44336))
                                .padding(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = Color(0xFFFF8A80),
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = errorMsg,
                                color = Color(0xFFFFCDD2),
                                fontSize = 11.sp,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                // Ações claras e acessíveis (>= 48dp)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    when {
                        isDownloading -> {
                            OutlinedButton(
                                onClick = { ModelDownloadManager.cancel(spec) },
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = null,
                                    tint = Color(0xFFFF8A80),
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Cancelar download", color = Color(0xFFFF8A80), fontSize = 13.sp)
                            }
                        }

                        st.installState == ModelInstallState.INSTALLED_READY -> {
                            FilledTonalButton(
                                onClick = {
                                    verifyingModels[spec.id] = true
                                    scope.launch {
                                        val res = withContext(Dispatchers.IO) {
                                            NeuralModelManager.verifyModelIntegrity(context, spec)
                                        }
                                        verifyingModels.remove(spec.id)
                                        Toast.makeText(
                                            context,
                                            "${spec.displayName}: ${res.sourceLocation}",
                                            Toast.LENGTH_LONG
                                        ).show()
                                        refresh()
                                    }
                                },
                                enabled = !isVerifyingThis,
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = CameraBlueDark,
                                    contentColor = AccentBlueLight
                                ),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.VerifiedUser,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(if (isVerifyingThis) "Testando..." else "Verificar", fontSize = 12.sp)
                            }
                            OutlinedButton(
                                onClick = { launchManualDownload(spec) },
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = "Reinstalar",
                                    tint = TextPrimary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            OutlinedButton(
                                onClick = {
                                    ModelDownloadManager.deleteInstalled(context, spec)
                                    lastErrors.remove(spec.id)
                                    Toast.makeText(context, "${spec.displayName} removido", Toast.LENGTH_SHORT).show()
                                    refresh()
                                },
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = "Excluir modelo",
                                    tint = Color(0xFFFF8A80),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }

                        else -> {
                            FilledTonalButton(
                                onClick = { launchManualDownload(spec) },
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = AccentBlue,
                                    contentColor = Color(0xFF061321)
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Download,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = if (st.installState == ModelInstallState.CORRUPTED || !errorMsg.isNullOrBlank()) {
                                        "Tentar novamente (${spec.approxSizeLabel})"
                                    } else {
                                        "Baixar modelo (${spec.approxSizeLabel})"
                                    },
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            }
        }

        // Preferências de rede para download
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(CameraSurface)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        wifiOnly = !wifiOnly
                        prefs.edit().putBoolean(KEY_WIFI_ONLY, wifiOnly).apply()
                    }
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Somente por Wi-Fi", color = TextPrimary, fontSize = 14.sp)
                    Text(
                        "Evita baixar modelos (~34 MB e ~103 MB) usando dados móveis",
                        color = TextSecondary,
                        fontSize = 12.sp
                    )
                }
                Switch(
                    checked = wifiOnly,
                    onCheckedChange = {
                        wifiOnly = it
                        prefs.edit().putBoolean(KEY_WIFI_ONLY, it).apply()
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color(0xFF061321),
                        checkedTrackColor = AccentBlue
                    )
                )
            }
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 14.dp),
                color = Color.White.copy(alpha = 0.06f)
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        autoDownload = !autoDownload
                        prefs.edit().putBoolean(KEY_AUTO_DOWNLOAD, autoDownload).apply()
                    }
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Download automático sob demanda", color = TextPrimary, fontSize = 14.sp)
                    Text(
                        "Baixa Real-ESRGAN ou NAFNet ao capturar com o modo correspondente",
                        color = TextSecondary,
                        fontSize = 12.sp
                    )
                }
                Switch(
                    checked = autoDownload,
                    onCheckedChange = {
                        autoDownload = it
                        prefs.edit().putBoolean(KEY_AUTO_DOWNLOAD, it).apply()
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color(0xFF061321),
                        checkedTrackColor = AccentBlue
                    )
                )
            }
        }
    }
}

private fun formatMb(bytes: Long): String {
    if (bytes <= 0L) return "0 MB"
    return String.format("%.1f MB", bytes.toFloat() / (1024f * 1024f))
}
