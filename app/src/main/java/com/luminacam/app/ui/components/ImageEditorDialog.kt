package com.luminacam.app.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Compare
import androidx.compose.material.icons.rounded.Redo
import androidx.compose.material.icons.rounded.Undo
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.luminacam.app.model.NormalizedRect
import com.luminacam.app.processing.BrushPoint
import com.luminacam.app.processing.CurveChannel
import com.luminacam.app.processing.CurvePoint
import com.luminacam.app.processing.LocalMaskType
import com.luminacam.app.processing.MultiFramePhotoProcessor
import com.luminacam.app.processing.ProEditorEngine
import com.luminacam.app.processing.ProEditorHistory
import com.luminacam.app.processing.ProEditorParams
import com.luminacam.app.ui.theme.AccentBlue
import com.luminacam.app.ui.theme.AccentBlueLight
import com.luminacam.app.ui.theme.CameraBlack
import com.luminacam.app.ui.theme.CameraBlueDark
import com.luminacam.app.ui.theme.CameraSurface
import com.luminacam.app.ui.theme.CameraSurfaceElevated
import com.luminacam.app.ui.theme.TextPrimary
import com.luminacam.app.ui.theme.TextSecondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class ProEditorTab(val label: String) {
    LIGHT("Luz"),
    COLOR("Cor"),
    CURVES("Curvas"),
    HSL("HSL"),
    MASKS("Máscaras"),
    OPTICAL("Ópticos"),
    DETAILS("Detalhes"),
    GEO("Geometria")
}

private enum class CropHandle { NONE, TL, TR, BL, BR, EDGE_TOP, EDGE_BOTTOM, EDGE_LEFT, EDGE_RIGHT, MOVE }

@Composable
fun ImageEditorDialog(
    sourceUri: Uri,
    onSaved: (Uri) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val history = remember(sourceUri) { ProEditorHistory() }
    var params by remember(sourceUri) { mutableStateOf(ProEditorParams()) }
    var canUndo by remember { mutableStateOf(false) }
    var canRedo by remember { mutableStateOf(false) }

    var previewBase by remember(sourceUri) { mutableStateOf<Bitmap?>(null) }
    var renderedPreview by remember { mutableStateOf<Bitmap?>(null) }
    var activeTab by remember { mutableStateOf(ProEditorTab.LIGHT) }
    var activeCurveChannel by remember { mutableStateOf(CurveChannel.RGB) }
    var compareOriginal by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }
    var eyedropperMode by remember { mutableStateOf(false) }
    var eraseBrush by remember { mutableStateOf(false) }

    // Recorte livre: estado visual do retângulo de recorte sobre a prévia
    var isCropMode by remember { mutableStateOf(false) }
    var cropRect by remember { mutableStateOf(params.cropRect) }
    var cropDragHandle by remember { mutableStateOf(CropHandle.NONE) }
    var cropDragStart by remember { mutableStateOf(Offset.Zero) }
    var cropRectStart by remember { mutableStateOf(NormalizedRect(0f, 0f, 1f, 1f)) }

    // Inicializa o retângulo de recorte visual com os parâmetros atuais do editor
    LaunchedEffect(Unit) {
        cropRect = params.cropRect
    }

    fun commit(next: ProEditorParams) {
        history.push(next)
        params = history.current
        canUndo = history.canUndo
        canRedo = history.canRedo
    }

    // Carrega prévia leve (<= 1080 px) mantendo o arquivo original intacto
    LaunchedEffect(sourceUri) {
        previewBase = withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.openInputStream(sourceUri)?.use { stream ->
                    val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                    BitmapFactory.decodeStream(stream, null, opts)
                }
            }.getOrNull()
        }
    }

    // Renderiza prévia em tempo real fora da main thread
    LaunchedEffect(previewBase, params) {
        val base = previewBase ?: return@LaunchedEffect
        val out = withContext(Dispatchers.Default) {
            ProEditorEngine.render(base, params)
        }
        val old = renderedPreview
        renderedPreview = out
        if (old != null && old !== base && !old.isRecycled) {
            old.recycle()
        }
    }

    Dialog(
        onDismissRequest = { if (!isSaving) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(CameraBlack)
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            // Barra superior estilo Pixel / Xperia
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(CameraSurface)
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { if (!isSaving) onDismiss() }) {
                        Icon(Icons.Rounded.Close, contentDescription = "Fechar", tint = TextPrimary)
                    }
                    IconButton(
                        enabled = canUndo,
                        onClick = {
                            params = history.undo()
                            canUndo = history.canUndo
                            canRedo = history.canRedo
                        }
                    ) {
                        Icon(Icons.Rounded.Undo, contentDescription = "Desfazer", tint = if (canUndo) TextPrimary else TextSecondary.copy(0.35f))
                    }
                    IconButton(
                        enabled = canRedo,
                        onClick = {
                            params = history.redo()
                            canUndo = history.canUndo
                            canRedo = history.canRedo
                        }
                    ) {
                        Icon(Icons.Rounded.Redo, contentDescription = "Refazer", tint = if (canRedo) TextPrimary else TextSecondary.copy(0.35f))
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "Redefinir",
                        color = AccentBlueLight,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable(enabled = !isSaving) { commit(ProEditorParams()) }
                            .padding(horizontal = 6.dp, vertical = 8.dp)
                    )
                    IconButton(onClick = { compareOriginal = !compareOriginal }) {
                        Icon(
                            Icons.Rounded.Compare,
                            contentDescription = "Antes/Depois",
                            tint = if (compareOriginal) AccentBlue else TextPrimary
                        )
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(AccentBlue)
                            .clickable(enabled = !isSaving) {
                                isSaving = true
                                scope.launch {
                                    val saved = withContext(Dispatchers.IO) {
                                        runCatching {
                                            val full = context.contentResolver.openInputStream(sourceUri)?.use { s ->
                                                BitmapFactory.decodeStream(s)
                                            } ?: return@runCatching null
                                            val finalBmp = ProEditorEngine.render(full, params)
                                            full.recycle()
                                            val uri = MultiFramePhotoProcessor.saveToGallery(context, finalBmp, "BRCamera_Edit")
                                            finalBmp.recycle()
                                            uri
                                        }.getOrNull()
                                    }
                                    isSaving = false
                                    if (saved != null) {
                                        Toast.makeText(context, "Cópia salva em resolução original", Toast.LENGTH_SHORT).show()
                                        onSaved(saved)
                                    } else {
                                        Toast.makeText(context, "Falha ao salvar edição", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                            .padding(horizontal = 14.dp, vertical = 7.dp)
                    ) {
                        if (isSaving) {
                            CircularProgressIndicator(strokeWidth = 2.dp, color = Color(0xFF061321), modifier = Modifier.size(16.dp))
                        } else {
                            Icon(Icons.Rounded.Check, contentDescription = "Salvar", tint = Color(0xFF061321), modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }

            // Área de visualização com gestos (conta-gotas HSL / máscara radial / pincel)
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(10.dp)
                    .pointerInput(eyedropperMode, activeTab, params.localMask.type, eraseBrush) {
                        detectTapGestures { offset ->
                            val base = previewBase ?: return@detectTapGestures
                            val nx = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                            val ny = (offset.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                            if (eyedropperMode && activeTab == ProEditorTab.HSL) {
                                val hue = ProEditorEngine.sampleHueAt(base, nx, ny)
                                commit(params.copy(hsl = params.hsl.copy(enabled = true, targetHueDeg = hue)))
                                eyedropperMode = false
                                Toast.makeText(context, "Cor selecionada (${hue.toInt()}°)", Toast.LENGTH_SHORT).show()
                            } else if (activeTab == ProEditorTab.MASKS && params.localMask.type == LocalMaskType.RADIAL) {
                                commit(params.copy(localMask = params.localMask.copy(centerX = nx, centerY = ny)))
                            }
                        }
                    }
                    .pointerInput(activeTab, params.localMask.type, eraseBrush, params.localMask.brushSize) {
                        detectDragGestures { change, _ ->
                            if (activeTab == ProEditorTab.MASKS && params.localMask.type == LocalMaskType.BRUSH) {
                                change.consume()
                                val nx = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                val ny = (change.position.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                val pt = BrushPoint(nx, ny, params.localMask.brushSize, eraseBrush)
                                commit(params.copy(localMask = params.localMask.copy(brushPoints = params.localMask.brushPoints + pt)))
                            }
                        }
                    }
            ) {
                val display = if (compareOriginal) previewBase else (renderedPreview ?: previewBase)
                if (display != null) {
                    Box(
                        modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(14.dp))
                    ) {
                        Image(
                            bitmap = display.asImageBitmap(),
                            contentDescription = "Prévia da edição",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )

                        // Overlay de recorte livre (exibido somente no modo recorte)
                        if (isCropMode) {
                            CropFreeOverlay(
                                rect = cropRect,
                                handle = cropDragHandle,
                                onDragStart = { handle, offset, rect ->
                                    cropDragHandle = handle
                                    cropDragStart = offset
                                    cropRectStart = rect
                                },
                                onDrag = { offset ->
                                    val dx = offset.x - cropDragStart.x
                                    val dy = offset.y - cropDragStart.y
                                    val w = 400f
                                    val h = 600f
                                    val nx = dx / w
                                    val ny = dy / h
                                    when (cropDragHandle) {
                                        CropHandle.MOVE -> {
                                            val n = cropRectStart
                                            cropRect = NormalizedRect(
                                                left = (n.left + nx).coerceIn(0f, 0.98f),
                                                top = (n.top + ny).coerceIn(0f, 0.98f),
                                                right = (n.right + nx).coerceIn(0.02f, 1f),
                                                bottom = (n.bottom + ny).coerceIn(0.02f, 1f)
                                            ).clamped()
                                        }
                                        CropHandle.TL -> {
                                            val n = cropRectStart
                                            cropRect = NormalizedRect(
                                                left = (n.left + nx).coerceIn(0f, n.right - 0.05f),
                                                top = (n.top + ny).coerceIn(0f, n.bottom - 0.05f),
                                                right = n.right,
                                                bottom = n.bottom
                                            ).clamped()
                                        }
                                        CropHandle.TR -> {
                                            val n = cropRectStart
                                            cropRect = NormalizedRect(
                                                left = n.left,
                                                top = (n.top + ny).coerceIn(0f, n.bottom - 0.05f),
                                                right = (n.right + nx).coerceIn(n.left + 0.05f, 1f),
                                                bottom = n.bottom
                                            ).clamped()
                                        }
                                        CropHandle.BL -> {
                                            val n = cropRectStart
                                            cropRect = NormalizedRect(
                                                left = (n.left + nx).coerceIn(0f, n.right - 0.05f),
                                                top = n.top,
                                                right = n.right,
                                                bottom = (n.bottom + ny).coerceIn(n.top + 0.05f, 1f)
                                            ).clamped()
                                        }
                                        CropHandle.BR -> {
                                            val n = cropRectStart
                                            cropRect = NormalizedRect(
                                                left = n.left,
                                                top = n.top,
                                                right = (n.right + nx).coerceIn(n.left + 0.05f, 1f),
                                                bottom = (n.bottom + ny).coerceIn(n.top + 0.05f, 1f)
                                            ).clamped()
                                        }
                                        CropHandle.EDGE_TOP -> {
                                            val n = cropRectStart
                                            cropRect = NormalizedRect(
                                                left = n.left,
                                                top = (n.top + ny).coerceIn(0f, n.bottom - 0.05f),
                                                right = n.right,
                                                bottom = n.bottom
                                            ).clamped()
                                        }
                                        CropHandle.EDGE_BOTTOM -> {
                                            val n = cropRectStart
                                            cropRect = NormalizedRect(
                                                left = n.left,
                                                top = n.top,
                                                right = n.right,
                                                bottom = (n.bottom + ny).coerceIn(n.top + 0.05f, 1f)
                                            ).clamped()
                                        }
                                        CropHandle.EDGE_LEFT -> {
                                            val n = cropRectStart
                                            cropRect = NormalizedRect(
                                                left = (n.left + nx).coerceIn(0f, n.right - 0.05f),
                                                top = n.top,
                                                right = n.right,
                                                bottom = n.bottom
                                            ).clamped()
                                        }
                                        CropHandle.EDGE_RIGHT -> {
                                            val n = cropRectStart
                                            cropRect = NormalizedRect(
                                                left = n.left,
                                                top = n.top,
                                                right = (n.right + nx).coerceIn(n.left + 0.05f, 1f),
                                                bottom = n.bottom
                                            ).clamped()
                                        }
                                        CropHandle.NONE -> Unit
                                    }
                                },
                                onDragEnd = {
                                    // Aplica o retângulo de recorte aos parâmetros do editor
                                    commit(params.copy(cropRect = cropRect))
                                    cropDragHandle = CropHandle.NONE
                                },
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                } else {
                    CircularProgressIndicator(color = AccentBlue)
                }
                if (compareOriginal) {
                    Text(
                        text = "Original",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(8.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(0.65f))
                            .padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }
            }

            // Painel inferior de abas e controles
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                    .background(CameraSurface)
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                ) {
                    ProEditorTab.entries.forEach { tab ->
                        val sel = tab == activeTab
                        Text(
                            text = tab.label,
                            color = if (sel) Color(0xFF061321) else TextPrimary,
                            fontSize = 11.sp,
                            fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (sel) AccentBlue else CameraSurfaceElevated)
                                .clickable { activeTab = tab }
                                .padding(horizontal = 13.dp, vertical = 6.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().height(250.dp).verticalScroll(rememberScrollState())
                ) {
                    when (activeTab) {
                        ProEditorTab.LIGHT -> {
                            ProSlider("Exposição", params.exposure, -2f..2f) { commit(params.copy(exposure = it)) }
                            ProSlider("Contraste", params.contrast, 0.5f..1.6f) { commit(params.copy(contrast = it)) }
                            ProSlider("Realces", params.highlights, -1f..1f) { commit(params.copy(highlights = it)) }
                            ProSlider("Sombras", params.shadows, -1f..1f) { commit(params.copy(shadows = it)) }
                            ProSlider("Brancos", params.whites, -1f..1f) { commit(params.copy(whites = it)) }
                            ProSlider("Pretos", params.blacks, -1f..1f) { commit(params.copy(blacks = it)) }
                            ProSlider("Brilho", params.brightness, -0.3f..0.3f) { commit(params.copy(brightness = it)) }
                        }
                        ProEditorTab.COLOR -> {
                            ProSlider("Temperatura", params.temperature, -1f..1f) { commit(params.copy(temperature = it)) }
                            ProSlider("Matiz verde / magenta", params.tint, -1f..1f) { commit(params.copy(tint = it)) }
                            ProSlider("Saturação", params.saturation, -1f..1f) { commit(params.copy(saturation = it)) }
                            ProSlider("Vibração", params.vibrance, -1f..1f) { commit(params.copy(vibrance = it)) }
                        }
                        ProEditorTab.CURVES -> {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                CurveChannel.entries.forEach { ch ->
                                    val sel = ch == activeCurveChannel
                                    Text(
                                        text = ch.label,
                                        color = if (sel) Color(0xFF061321) else TextPrimary,
                                        fontSize = 11.sp,
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(if (sel) AccentBlue else CameraSurfaceElevated)
                                            .clickable { activeCurveChannel = ch }
                                            .padding(horizontal = 12.dp, vertical = 4.dp)
                                    )
                                }
                                Text(
                                    text = "Reset",
                                    color = AccentBlueLight,
                                    fontSize = 11.sp,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(CameraBlueDark)
                                        .clickable {
                                            commit(params.copy(curves = params.curves.withPoints(activeCurveChannel, listOf(CurvePoint(0f, 0f), CurvePoint(1f, 1f)))))
                                        }
                                        .padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }
                            ToneCurveEditor(
                                channel = activeCurveChannel,
                                points = params.curves.pointsFor(activeCurveChannel),
                                onPointsChange = { pts ->
                                    commit(params.copy(curves = params.curves.withPoints(activeCurveChannel, pts)))
                                }
                            )
                        }
                        ProEditorTab.HSL -> {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = if (eyedropperMode) "Toque na foto..." else "Conta-gotas",
                                    color = if (eyedropperMode) Color(0xFF061321) else AccentBlueLight,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(if (eyedropperMode) AccentBlue else CameraBlueDark)
                                        .clickable { eyedropperMode = !eyedropperMode }
                                        .padding(horizontal = 12.dp, vertical = 6.dp)
                                )
                                Text(
                                    text = if (params.hsl.enabled) "Alvo: ${params.hsl.targetHueDeg.toInt()}°" else "Desativado",
                                    color = TextSecondary,
                                    fontSize = 11.sp
                                )
                            }
                            ProSlider("Matiz", params.hsl.hueShiftDeg, -90f..90f) { commit(params.copy(hsl = params.hsl.copy(hueShiftDeg = it))) }
                            ProSlider("Saturação", params.hsl.satShift, -1f..1f) { commit(params.copy(hsl = params.hsl.copy(satShift = it))) }
                            ProSlider("Luminância", params.hsl.lumShift, -0.6f..0.6f) { commit(params.copy(hsl = params.hsl.copy(lumShift = it))) }
                            ProSlider("Intervalo", params.hsl.rangeDeg, 10f..90f) { commit(params.copy(hsl = params.hsl.copy(rangeDeg = it))) }
                            ProSlider("Suavidade", params.hsl.softnessDeg, 5f..60f) { commit(params.copy(hsl = params.hsl.copy(softnessDeg = it))) }
                        }
                        ProEditorTab.MASKS -> {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                                LocalMaskType.entries.forEach { mt ->
                                    val sel = params.localMask.type == mt
                                    Text(
                                        text = mt.label,
                                        color = if (sel) Color(0xFF061321) else TextPrimary,
                                        fontSize = 11.sp,
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(if (sel) AccentBlue else CameraSurfaceElevated)
                                            .clickable { commit(params.copy(localMask = params.localMask.copy(type = mt))) }
                                            .padding(horizontal = 11.dp, vertical = 5.dp)
                                    )
                                }
                            }
                            if (params.localMask.type != LocalMaskType.NONE) {
                                Row(horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                    Text("Inverter máscara", color = TextPrimary, fontSize = 12.sp)
                                    Switch(
                                        checked = params.localMask.invert,
                                        onCheckedChange = { commit(params.copy(localMask = params.localMask.copy(invert = it))) },
                                        colors = SwitchDefaults.colors(checkedThumbColor = Color(0xFF061321), checkedTrackColor = AccentBlue)
                                    )
                                }
                                if (params.localMask.type == LocalMaskType.BRUSH) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(
                                            text = if (eraseBrush) "Modo: Borracha" else "Modo: Pintar",
                                            color = AccentBlueLight,
                                            fontSize = 11.sp,
                                            modifier = Modifier.clip(CircleShape).background(CameraBlueDark).clickable { eraseBrush = !eraseBrush }.padding(horizontal = 10.dp, vertical = 4.dp)
                                        )
                                        Text(
                                            text = "Limpar",
                                            color = Color(0xFFFF8A80),
                                            fontSize = 11.sp,
                                            modifier = Modifier.clip(CircleShape).background(CameraBlueDark).clickable { commit(params.copy(localMask = params.localMask.copy(brushPoints = emptyList()))) }.padding(horizontal = 10.dp, vertical = 4.dp)
                                        )
                                    }
                                    ProSlider("Tamanho pincel", params.localMask.brushSize, 0.03f..0.22f) { commit(params.copy(localMask = params.localMask.copy(brushSize = it))) }
                                }
                                ProSlider("Exposição local", params.localMask.exposure, -1.5f..1.5f) { commit(params.copy(localMask = params.localMask.copy(exposure = it))) }
                                ProSlider("Contraste local", params.localMask.contrast, -1f..1f) { commit(params.copy(localMask = params.localMask.copy(contrast = it))) }
                                ProSlider("Temperatura local", params.localMask.temperature, -1f..1f) { commit(params.copy(localMask = params.localMask.copy(temperature = it))) }
                                ProSlider("Saturação local", params.localMask.saturation, -1f..1f) { commit(params.copy(localMask = params.localMask.copy(saturation = it))) }
                                ProSlider("Sombras locais", params.localMask.shadows, -1f..1f) { commit(params.copy(localMask = params.localMask.copy(shadows = it))) }
                            }
                        }
                        ProEditorTab.OPTICAL -> {
                            ProSlider("Bloom", params.optical.bloomIntensity, 0f..1f) { commit(params.copy(optical = params.optical.copy(bloomIntensity = it))) }
                            ProSlider("Glow", params.optical.glowIntensity, 0f..1f) { commit(params.copy(optical = params.optical.copy(glowIntensity = it))) }
                            ProSlider("Halation", params.optical.halationIntensity, 0f..1f) { commit(params.copy(optical = params.optical.copy(halationIntensity = it))) }
                        }
                        ProEditorTab.DETAILS -> {
                            ProSlider("Nitidez", params.sharpness, 0f..1f) { commit(params.copy(sharpness = it)) }
                            ProSlider("Textura", params.texture, 0f..1f) { commit(params.copy(texture = it)) }
                            ProSlider("Vinheta", params.vignette, -0.5f..0.8f) { commit(params.copy(vignette = it)) }
                            ProSlider("Grão", params.filmGrain, 0f..1f) { commit(params.copy(filmGrain = it)) }
                        }
                        ProEditorTab.GEO -> {
                            // Botão para ativar o modo recorte livre sobre a imagem
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(if (isCropMode) AccentBlue else CameraBlueDark)
                                        .clickable { isCropMode = !isCropMode }
                                        .padding(horizontal = 12.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        text = if (isCropMode) "Recorte: Ativo" else "Recorte livre",
                                        color = if (isCropMode) Color(0xFF061321) else AccentBlueLight,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(CameraBlueDark)
                                        .clickable {
                                            cropRect = NormalizedRect(0f, 0f, 1f, 1f)
                                            commit(params.copy(cropRect = NormalizedRect(0f, 0f, 1f, 1f)))
                                        }
                                        .padding(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        text = "Resetar",
                                        color = AccentBlueLight,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                            // Proporções predefinidas (opcionais, nunca limitações)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                                listOf(
                                    Pair("Livre", NormalizedRect(0f, 0f, 1f, 1f)),
                                    Pair("1:1", NormalizedRect(0f, 0f, 1f, 1f)),
                                    Pair("3:4", NormalizedRect(0f, 0f, 1f, 1f)),
                                    Pair("4:3", NormalizedRect(0f, 0f, 1f, 1f)),
                                    Pair("16:9", NormalizedRect(0f, 0f, 1f, 1f))
                                ).forEach { (label, _) ->
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(CameraSurfaceElevated)
                                            .clickable {
                                                // Aplica proporção predefinida mantendo o centro
                                                val curW = cropRect.width
                                                val curH = cropRect.height
                                                val targetRatio = when (label) {
                                                    "1:1" -> 1f
                                                    "3:4" -> 3f / 4f
                                                    "4:3" -> 4f / 3f
                                                    "16:9" -> 16f / 9f
                                                    else -> curW / curH
                                                }
                                                val newW = if (curW / curH > targetRatio) curH * targetRatio else curW
                                                val newH = if (curW / curH > targetRatio) curH else curW / targetRatio
                                                val halfW = newW / 2f
                                                val halfH = newH / 2f
                                                cropRect = NormalizedRect(
                                                    left = (cropRect.centerX - halfW).coerceIn(0f, 1f - newW),
                                                    top = (cropRect.centerY - halfH).coerceIn(0f, 1f - newH),
                                                    right = (cropRect.centerX + halfW).coerceIn(newW, 1f),
                                                    bottom = (cropRect.centerY + halfH).coerceIn(newH, 1f)
                                                ).clamped()
                                                commit(params.copy(cropRect = cropRect))
                                            }
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                    ) {
                                        Text(
                                            text = label,
                                            color = TextPrimary,
                                            fontSize = 10.sp
                                        )
                                    }
                                }
                            }
                            ProSlider("Endireitar", params.straightenDegrees, -25f..25f) { commit(params.copy(straightenDegrees = it)) }
                            ProSlider("Perspectiva H", params.perspectiveH, -1f..1f) { commit(params.copy(perspectiveH = it)) }
                            ProSlider("Perspectiva V", params.perspectiveV, -1f..1f) { commit(params.copy(perspectiveV = it)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToneCurveEditor(
    channel: CurveChannel,
    points: List<CurvePoint>,
    onPointsChange: (List<CurvePoint>) -> Unit
) {
    val lineColor = when (channel) {
        CurveChannel.RGB -> TextPrimary
        CurveChannel.RED -> Color(0xFFFF6B6B)
        CurveChannel.GREEN -> Color(0xFF69F0AE)
        CurveChannel.BLUE -> AccentBlue
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(126.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(CameraSurfaceElevated)
            .pointerInput(points) {
                detectTapGestures { offset ->
                    val nx = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0.02f, 0.98f)
                    val ny = (1f - offset.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                    val replaced = points.filterNot { kotlin.math.abs(it.x - nx) < 0.08f && it.x > 0.02f && it.x < 0.98f }
                    onPointsChange((replaced + CurvePoint(nx, ny)).sortedBy { it.x })
                }
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize().padding(8.dp)) {
            val w = size.width
            val h = size.height
            // Grade sutil 4x4
            for (i in 1..3) {
                val p = i / 4f
                drawLine(Color.White.copy(0.08f), Offset(w * p, 0f), Offset(w * p, h), 1f)
                drawLine(Color.White.copy(0.08f), Offset(0f, h * p), Offset(w, h * p), 1f)
            }
            val sorted = points.sortedBy { it.x }
            if (sorted.size >= 2) {
                val path = Path()
                sorted.forEachIndexed { idx, pt ->
                    val px = pt.x * w
                    val py = (1f - pt.y) * h
                    if (idx == 0) path.moveTo(px, py) else path.lineTo(px, py)
                }
                drawPath(path, lineColor, style = Stroke(width = 3f))
            }
            sorted.forEach { pt ->
                drawCircle(lineColor, radius = 6f, center = Offset(pt.x * w, (1f - pt.y) * h))
            }
        }
    }
}

@Composable
private fun ProSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            Text(label, color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            Text(String.format("%.2f", value), color = AccentBlueLight, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
            colors = SliderDefaults.colors(thumbColor = AccentBlue, activeTrackColor = AccentBlue),
            modifier = Modifier.height(34.dp)
        )
    }
}

/**
 * Overlay de recorte livre sobre a prévia da imagem.
 * Desenha o retângulo de recorte com alças nos 4 cantos e 4 bordas,
 * permitindo arrastar livremente, redimensionar e reposicionar.
 * Detecta dinamicamente onde o toque inicia: dentro do retângulo = mover,
 * em alça = redimensionar aquela alça específica.
 */
@Composable
private fun CropFreeOverlay(
    rect: NormalizedRect,
    handle: CropHandle,
    onDragStart: (CropHandle, Offset, NormalizedRect) -> Unit,
    onDrag: (Offset) -> Unit,
    onDragEnd: () -> Unit,
    modifier: Modifier = Modifier
) {
    var overlaySize by remember { mutableStateOf(Size.Zero) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { layout ->
                overlaySize = Size(layout.size.width.toFloat(), layout.size.height.toFloat())
            }
    ) {
        val w = overlaySize.width.coerceAtLeast(1f)
        val h = overlaySize.height.coerceAtLeast(1f)

        val left = rect.left * w
        val top = rect.top * h
        val right = rect.right * w
        val bottom = rect.bottom * h
        val handleSize = 16f
        val half = handleSize / 2f

        // Detecta a alça usando o retângulo mais recente.
        fun detectHandleAt(ox: Float, oy: Float, targetRect: NormalizedRect): CropHandle {
            val targetLeft = targetRect.left * w
            val targetTop = targetRect.top * h
            val targetRight = targetRect.right * w
            val targetBottom = targetRect.bottom * h

            val cornerHit = listOf(
                Pair(Offset(targetLeft, targetTop), CropHandle.TL),
                Pair(Offset(targetRight, targetTop), CropHandle.TR),
                Pair(Offset(targetLeft, targetBottom), CropHandle.BL),
                Pair(Offset(targetRight, targetBottom), CropHandle.BR)
            )
            for ((center, hdl) in cornerHit) {
                val dx = ox - center.x
                val dy = oy - center.y
                if (kotlin.math.sqrt(dx * dx + dy * dy) <= handleSize * 1.5f) return hdl
            }

            val edgeHit = listOf(
                Pair(Offset((targetLeft + targetRight) / 2f, targetTop), CropHandle.EDGE_TOP),
                Pair(Offset((targetLeft + targetRight) / 2f, targetBottom), CropHandle.EDGE_BOTTOM),
                Pair(Offset(targetLeft, (targetTop + targetBottom) / 2f), CropHandle.EDGE_LEFT),
                Pair(Offset(targetRight, (targetTop + targetBottom) / 2f), CropHandle.EDGE_RIGHT)
            )
            for ((center, hdl) in edgeHit) {
                if (kotlin.math.abs(ox - center.x) <= handleSize &&
                    kotlin.math.abs(oy - center.y) <= handleSize) return hdl
            }

            if (ox >= targetLeft && ox <= targetRight &&
                oy >= targetTop && oy <= targetBottom) return CropHandle.MOVE
            return CropHandle.NONE
        }

        val latestRect by rememberUpdatedState(rect)
        val latestOnDragStart by rememberUpdatedState(onDragStart)
        val latestOnDrag by rememberUpdatedState(onDrag)
        val latestOnDragEnd by rememberUpdatedState(onDragEnd)

        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(overlaySize) {
                    var activeDragHandle = CropHandle.NONE
                    detectDragGestures(
                        onDragStart = { touchPos ->
                            val startRect = latestRect
                            val detected = detectHandleAt(touchPos.x, touchPos.y, startRect)
                            activeDragHandle = detected
                            if (detected != CropHandle.NONE) {
                                latestOnDragStart(detected, touchPos, startRect)
                            }
                        },
                        onDrag = { change, _ ->
                            if (activeDragHandle != CropHandle.NONE) {
                                change.consume()
                                latestOnDrag(change.position)
                            }
                        },
                        onDragEnd = {
                            if (activeDragHandle != CropHandle.NONE) {
                                latestOnDragEnd()
                            }
                            activeDragHandle = CropHandle.NONE
                        },
                        onDragCancel = {
                            activeDragHandle = CropHandle.NONE
                        }
                    )
                }
        ) {
            // Fundo escurecido fora da área de recorte
            drawRect(
                color = Color.Black.copy(0.45f),
                topLeft = Offset.Zero,
                size = Size(w, h)
            )

            // Borda do retângulo de recorte
            val stroke = 2.5f
            drawLine(
                color = Color.White,
                start = Offset(left, top),
                end = Offset(right, top),
                strokeWidth = stroke
            )
            drawLine(
                color = Color.White,
                start = Offset(left, bottom),
                end = Offset(right, bottom),
                strokeWidth = stroke
            )
            drawLine(
                color = Color.White,
                start = Offset(left, top),
                end = Offset(left, bottom),
                strokeWidth = stroke
            )
            drawLine(
                color = Color.White,
                start = Offset(right, top),
                end = Offset(right, bottom),
                strokeWidth = stroke
            )

            // Alças nos cantos
            val cornerHandles = listOf(
                Pair(Offset(left - half, top - half), CropHandle.TL),
                Pair(Offset(right - half, top - half), CropHandle.TR),
                Pair(Offset(left - half, bottom - half), CropHandle.BL),
                Pair(Offset(right - half, bottom - half), CropHandle.BR)
            )
            for ((pos, hdl) in cornerHandles) {
                val active = handle == hdl
                drawCircle(
                    color = if (active) AccentBlue else Color.White,
                    center = Offset(pos.x + half, pos.y + half),
                    radius = half,
                    style = Stroke(width = if (active) 3f else 2f)
                )
            }

            // Alças nas bordas
            val edgeHandles = listOf(
                Pair(Offset((left + right) / 2 - half, top - half), CropHandle.EDGE_TOP),
                Pair(Offset((left + right) / 2 - half, bottom - half), CropHandle.EDGE_BOTTOM),
                Pair(Offset(left - half, (top + bottom) / 2 - half), CropHandle.EDGE_LEFT),
                Pair(Offset(right - half, (top + bottom) / 2 - half), CropHandle.EDGE_RIGHT)
            )
            for ((pos, hdl) in edgeHandles) {
                val active = handle == hdl
                drawRect(
                    color = if (active) AccentBlue else Color.White,
                    topLeft = pos,
                    size = Size(handleSize, handleSize)
                )
            }
        }
    }
}
