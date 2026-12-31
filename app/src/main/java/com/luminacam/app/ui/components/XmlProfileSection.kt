package com.luminacam.app.ui.components

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.luminacam.app.processing.AdvancedCompPhotoConfig
import com.luminacam.app.processing.LibPatcherConfig
import com.luminacam.app.processing.ProcessingXmlProfile
import com.luminacam.app.processing.XmlImportReport
import com.luminacam.app.processing.XmlProfileManager
import com.luminacam.app.ui.theme.AccentBlue
import com.luminacam.app.ui.theme.AccentBlueLight
import com.luminacam.app.ui.theme.CameraBlueDark
import com.luminacam.app.ui.theme.CameraSurface
import com.luminacam.app.ui.theme.CameraSurfaceElevated
import com.luminacam.app.ui.theme.TextPrimary
import com.luminacam.app.ui.theme.TextSecondary

/**
 * Gerenciador completo de perfis XML estilo GCam para o LuminaCam:
 * - Importa XMLs nativos LuminaCam (v1/v2) e interpreta XMLs GCam/LMC/BSG (<map>)
 * - Exibe relatório transparente de parâmetros aplicados, avisos e tags não suportadas
 * - Salva as configurações atuais como novo perfil XML, exporta, renomeia, duplica, exclui
 * - Troca de perfil ao vivo (sem reiniciar o app) e restauração do perfil padrão
 */
@Composable
fun XmlProfileSection(
    context: Context,
    config: AdvancedCompPhotoConfig,
    libPatcher: LibPatcherConfig,
    xmlProfiles: List<ProcessingXmlProfile>,
    onApplyXmlProfile: (ProcessingXmlProfile) -> Unit,
    onRefreshXmlProfiles: (List<ProcessingXmlProfile>) -> Unit,
    onRestoreFactoryDefaults: () -> Unit,
    modifier: Modifier = Modifier
) {
    var pendingReport by remember { mutableStateOf<XmlImportReport?>(null) }
    var importNameText by remember { mutableStateOf("") }
    var importErrorText by remember { mutableStateOf<String?>(null) }
    var showSaveCurrentDialog by remember { mutableStateOf(false) }
    var saveCurrentName by remember { mutableStateOf("") }
    var renameTarget by remember { mutableStateOf<ProcessingXmlProfile?>(null) }
    var renameText by remember { mutableStateOf("") }
    var inspectTarget by remember { mutableStateOf<ProcessingXmlProfile?>(null) }
    var exportTarget by remember { mutableStateOf<ProcessingXmlProfile?>(null) }

    val activeProfile = remember(xmlProfiles, config.activeXmlProfileId) {
        xmlProfiles.firstOrNull { it.id == config.activeXmlProfileId }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val fileName = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
        val xmlText = runCatching {
            context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
        }.getOrNull()

        if (xmlText.isNullOrBlank()) {
            importErrorText = "Não foi possível ler o arquivo selecionado ou ele está vazio."
            return@rememberLauncherForActivityResult
        }

        val fallback = fileName?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: "Perfil Importado"
        val result = XmlProfileManager.importXmlWithReport(xmlText, fallbackName = fallback)
        result.onSuccess { report ->
            importNameText = report.profile.name
            pendingReport = report
        }.onFailure { err ->
            importErrorText = err.message ?: "O arquivo XML selecionado é inválido ou incompatível."
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/xml")
    ) { uri: Uri? ->
        val target = exportTarget
        exportTarget = null
        if (uri == null || target == null) return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(XmlProfileManager.serializeToXml(target).toByteArray(Charsets.UTF_8))
            }
        }.onSuccess {
            Toast.makeText(context, "XML '${target.name}' exportado com sucesso", Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(context, "Erro ao exportar arquivo XML", Toast.LENGTH_SHORT).show()
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = modifier.fillMaxWidth()) {
        // Resumo do perfil ativo
        Column(
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(CameraSurface)
                .padding(14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Description,
                    contentDescription = null,
                    tint = AccentBlue,
                    modifier = Modifier.size(20.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = activeProfile?.name ?: "Padrão da câmera (nenhum XML ativo)",
                        color = TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = activeProfile?.let {
                            "${it.sourceFormat} • ${if (it.hdrScapeEnabled) "HDR Scape ativo" else "HDR Scape off"} • Nitidez ${(it.sharpness * 100).toInt()}%"
                        } ?: "Importe um arquivo .xml ou selecione um perfil abaixo.",
                        color = TextSecondary,
                        fontSize = 11.sp
                    )
                }
            }
        }

        // Botões principais de ação
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            FilledTonalButton(
                onClick = { importLauncher.launch(arrayOf("text/xml", "application/xml", "*/*")) },
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = AccentBlue,
                    contentColor = Color(0xFF061321)
                ),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Importar XML", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
            OutlinedButton(
                onClick = {
                    saveCurrentName = "Meu Perfil"
                    showSaveCurrentDialog = true
                },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, tint = AccentBlueLight, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Salvar atual", color = AccentBlueLight, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
        }

        // Lista de perfis salvos (padrão e importados)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(CameraSurface)
        ) {
            xmlProfiles.forEachIndexed { idx, profile ->
                val isActive = config.activeXmlProfileId == profile.id
                var menuOpen by remember { mutableStateOf(false) }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(if (isActive) CameraBlueDark.copy(alpha = 0.65f) else Color.Transparent)
                        .clickable {
                            onApplyXmlProfile(profile)
                            Toast.makeText(context, "Perfil '${profile.name}' aplicado", Toast.LENGTH_SHORT).show()
                        }
                        .padding(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 10.dp)
                ) {
                    Icon(
                        imageVector = if (isActive) Icons.Rounded.CheckCircle else Icons.Rounded.Description,
                        contentDescription = null,
                        tint = if (isActive) AccentBlue else TextSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = profile.name,
                            color = if (isActive) AccentBlueLight else TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = buildString {
                                append(if (profile.isDefault) "Padrão" else "Importado")
                                append(" • ")
                                append(profile.sourceFormat)
                                if (profile.hdrScapeEnabled) append(" • HDR Scape")
                            },
                            color = TextSecondary,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = "Opções do perfil",
                                tint = TextSecondary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        DropdownMenu(
                            expanded = menuOpen,
                            onDismissRequest = { menuOpen = false },
                            modifier = Modifier.background(CameraSurfaceElevated)
                        ) {
                            DropdownMenuItem(
                                text = { Text("Ver parâmetros", color = TextPrimary) },
                                leadingIcon = { Icon(Icons.Rounded.Info, null, tint = AccentBlue) },
                                onClick = {
                                    menuOpen = false
                                    inspectTarget = profile
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Exportar XML", color = TextPrimary) },
                                leadingIcon = { Icon(Icons.Rounded.Download, null, tint = AccentBlueLight) },
                                onClick = {
                                    menuOpen = false
                                    exportTarget = profile
                                    val safeFile = profile.name.replace(Regex("[^a-zA-Z0-9_-]"), "_")
                                    exportLauncher.launch("${safeFile}_luminacam.xml")
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Duplicar", color = TextPrimary) },
                                leadingIcon = { Icon(Icons.Rounded.ContentCopy, null, tint = TextSecondary) },
                                onClick = {
                                    menuOpen = false
                                    XmlProfileManager.duplicateProfile(context, profile)
                                    onRefreshXmlProfiles(XmlProfileManager.listProfiles(context))
                                }
                            )
                            if (!profile.isDefault) {
                                DropdownMenuItem(
                                    text = { Text("Renomear", color = TextPrimary) },
                                    leadingIcon = { Icon(Icons.Rounded.Edit, null, tint = TextSecondary) },
                                    onClick = {
                                        menuOpen = false
                                        renameText = profile.name
                                        renameTarget = profile
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Excluir", color = Color(0xFFFF8A80)) },
                                    leadingIcon = { Icon(Icons.Rounded.DeleteOutline, null, tint = Color(0xFFFF8A80)) },
                                    onClick = {
                                        menuOpen = false
                                        XmlProfileManager.deleteProfile(context, profile.id)
                                        onRefreshXmlProfiles(XmlProfileManager.listProfiles(context))
                                        Toast.makeText(context, "Perfil removido", Toast.LENGTH_SHORT).show()
                                    }
                                )
                            }
                        }
                    }
                }

                if (idx < xmlProfiles.lastIndex) {
                    HorizontalDivider(
                        modifier = Modifier.padding(start = 46.dp, end = 14.dp),
                        color = Color.White.copy(alpha = 0.06f)
                    )
                }
            }
        }

        // Restaurar padrões
        Row(
            horizontalArrangement = Arrangement.End,
            modifier = Modifier.fillMaxWidth()
        ) {
            TextButton(onClick = {
                val restored = XmlProfileManager.restoreDefaultProfiles(context)
                onRefreshXmlProfiles(restored)
                onRestoreFactoryDefaults()
                Toast.makeText(context, "Configurações e perfil padrão restaurados", Toast.LENGTH_SHORT).show()
            }) {
                Icon(Icons.Rounded.Restore, contentDescription = null, tint = AccentBlueLight, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Restaurar padrão original", color = AccentBlueLight, fontSize = 12.sp)
            }
        }
    }

    // Diálogo de revisão e relatório transparente ao importar XML
    val report = pendingReport
    if (report != null) {
        AlertDialog(
            onDismissRequest = { pendingReport = null },
            containerColor = CameraSurfaceElevated,
            title = {
                Text(
                    text = "Importar perfil XML",
                    color = TextPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold
                )
            },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Text(
                        text = "Formato detectado: ${report.sourceFormat}",
                        color = AccentBlueLight,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )

                    OutlinedTextField(
                        value = importNameText,
                        onValueChange = { importNameText = it },
                        label = { Text("Nome do perfil") },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = AccentBlue,
                            focusedLabelColor = AccentBlue,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (report.warnings.isNotEmpty()) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0x22FF9800))
                                .padding(10.dp)
                        ) {
                            report.warnings.forEach { warn ->
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Icon(Icons.Rounded.WarningAmber, null, tint = Color(0xFFFFB74D), modifier = Modifier.size(16.dp))
                                    Text(warn, color = Color(0xFFFFE0B2), fontSize = 11.sp)
                                }
                            }
                        }
                    }

                    Text(
                        text = "Parâmetros compatíveis (${report.appliedMappings.size})",
                        color = Color(0xFF81C784),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    report.appliedMappings.take(18).forEach { m ->
                        Text(
                            text = "• ${m.mappedTarget}: ${m.appliedValue} (${m.sourceKey})",
                            color = TextPrimary,
                            fontSize = 11.sp
                        )
                    }
                    if (report.appliedMappings.size > 18) {
                        Text(
                            text = "... e mais ${report.appliedMappings.size - 18} parâmetros.",
                            color = TextSecondary,
                            fontSize = 11.sp
                        )
                    }

                    if (report.unsupportedParameters.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Parâmetros sem equivalente (${report.unsupportedParameters.size})",
                            color = Color(0xFFFFB74D),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = report.unsupportedParameters.take(20).joinToString(", ") +
                                if (report.unsupportedParameters.size > 20) " …" else "",
                            color = TextSecondary,
                            fontSize = 10.sp
                        )
                    }
                }
            },
            confirmButton = {
                FilledTonalButton(
                    onClick = {
                        val finalName = importNameText.trim().ifEmpty { report.profile.name }
                        val saved = report.profile.copy(
                            name = finalName,
                            isDefault = false
                        )
                        XmlProfileManager.saveProfile(context, saved)
                        onRefreshXmlProfiles(XmlProfileManager.listProfiles(context))
                        onApplyXmlProfile(saved)
                        pendingReport = null
                        Toast.makeText(context, "Perfil '$finalName' salvo e ativado!", Toast.LENGTH_SHORT).show()
                    },
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = AccentBlue,
                        contentColor = Color(0xFF061321)
                    )
                ) {
                    Text("Salvar e aplicar", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingReport = null }) {
                    Text("Cancelar", color = TextSecondary)
                }
            }
        )
    }

    // Erro claro de validação XML
    if (importErrorText != null) {
        AlertDialog(
            onDismissRequest = { importErrorText = null },
            containerColor = CameraSurfaceElevated,
            title = { Text("Não foi possível importar XML", color = Color(0xFFFF8A80), fontWeight = FontWeight.SemiBold) },
            text = { Text(importErrorText.orEmpty(), color = TextPrimary, fontSize = 13.sp) },
            confirmButton = {
                TextButton(onClick = { importErrorText = null }) {
                    Text("Entendi", color = AccentBlue)
                }
            }
        )
    }

    // Salvar estado atual como novo perfil XML
    if (showSaveCurrentDialog) {
        AlertDialog(
            onDismissRequest = { showSaveCurrentDialog = false },
            containerColor = CameraSurfaceElevated,
            title = { Text("Salvar perfil atual", color = TextPrimary, fontWeight = FontWeight.SemiBold) },
            text = {
                OutlinedTextField(
                    value = saveCurrentName,
                    onValueChange = { saveCurrentName = it },
                    label = { Text("Nome do novo perfil") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = AccentBlue,
                        focusedLabelColor = AccentBlue,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                FilledTonalButton(
                    onClick = {
                        val created = XmlProfileManager.createFromCurrent(
                            name = saveCurrentName,
                            adv = config,
                            lib = libPatcher
                        )
                        XmlProfileManager.saveProfile(context, created)
                        onRefreshXmlProfiles(XmlProfileManager.listProfiles(context))
                        onApplyXmlProfile(created)
                        showSaveCurrentDialog = false
                        Toast.makeText(context, "Perfil '${created.name}' salvo e ativado", Toast.LENGTH_SHORT).show()
                    },
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = AccentBlue,
                        contentColor = Color(0xFF061321)
                    )
                ) {
                    Text("Salvar", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showSaveCurrentDialog = false }) {
                    Text("Cancelar", color = TextSecondary)
                }
            }
        )
    }

    // Renomear perfil
    val ren = renameTarget
    if (ren != null) {
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            containerColor = CameraSurfaceElevated,
            title = { Text("Renomear perfil", color = TextPrimary, fontWeight = FontWeight.SemiBold) },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text("Novo nome") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = AccentBlue,
                        focusedLabelColor = AccentBlue,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    XmlProfileManager.renameProfile(context, ren, renameText)
                    onRefreshXmlProfiles(XmlProfileManager.listProfiles(context))
                    renameTarget = null
                }) {
                    Text("Salvar", color = AccentBlue, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) {
                    Text("Cancelar", color = TextSecondary)
                }
            }
        )
    }

    // Inspecionar parâmetros do perfil
    val insp = inspectTarget
    if (insp != null) {
        AlertDialog(
            onDismissRequest = { inspectTarget = null },
            containerColor = CameraSurfaceElevated,
            title = { Text(insp.name, color = TextPrimary, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.verticalScroll(rememberScrollState())
                ) {
                    Text("Origem: ${insp.sourceFormat} (schema v${insp.version})", color = AccentBlueLight, fontSize = 12.sp)
                    if (insp.description.isNotBlank()) {
                        Text(insp.description, color = TextSecondary, fontSize = 12.sp)
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text("• HDR Scape: ${if (insp.hdrScapeEnabled) "Ativo (${(insp.hdrScapeStrength * 100).toInt()}%)" else "Desativado"}", color = TextPrimary, fontSize = 12.sp)
                    Text("• Exposição EV: ${String.format("%+.2f", insp.exposureEv)}", color = TextPrimary, fontSize = 12.sp)
                    Text("• Contraste / Saturação: ${String.format("%.2f / %.2f", insp.contrast, insp.saturation)}", color = TextPrimary, fontSize = 12.sp)
                    Text("• Gamma / Preto: ${String.format("%.2f / %.3f", insp.gamma, insp.blackLevel)}", color = TextPrimary, fontSize = 12.sp)
                    Text("• Sombras / Altas luzes: ${String.format("%.2f / %.2f", insp.shadows, insp.highlights)}", color = TextPrimary, fontSize = 12.sp)
                    Text("• Nitidez: ${(insp.sharpness * 100).toInt()}%", color = TextPrimary, fontSize = 12.sp)
                    Text("• Denoise Luma / Croma: ${(insp.noiseReduction * 100).toInt()}% / ${(insp.chromaNoiseReduction * 100).toInt()}%", color = TextPrimary, fontSize = 12.sp)
                    Text("• Balanço de branco (calor): ${String.format("%+.3f", insp.whiteBalanceWarmth)}", color = TextPrimary, fontSize = 12.sp)
                    Text("• Super-resolução: ${if (insp.superResEnabled) "Ativa (${String.format("%.1fx", insp.extraResolutionMultiplier)})" else "Desativada"}", color = TextPrimary, fontSize = 12.sp)
                    Text("• Fusão multi-quadro: ${if (insp.burstFusionEnabled) "Ativa" else "Desativada"}", color = TextPrimary, fontSize = 12.sp)
                    Text("• Baixa luz (Night Sight): ${if (insp.aiLowLightEnabled) "Ativo" else "Desativado"}", color = TextPrimary, fontSize = 12.sp)
                    Text("• Correção de lente: ${if (insp.lensCorrectionEnabled) "Ativa" else "Desativada"}", color = TextPrimary, fontSize = 12.sp)
                }
            },
            confirmButton = {
                TextButton(onClick = { inspectTarget = null }) {
                    Text("Fechar", color = AccentBlue)
                }
            }
        )
    }
}
