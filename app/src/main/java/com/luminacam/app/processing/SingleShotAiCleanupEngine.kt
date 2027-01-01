package com.luminacam.app.processing

import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.roundToInt

data class SingleShotCleanupResult(
    val bitmap: Bitmap,
    val nativeWidth: Int,
    val nativeHeight: Int,
    val outputWidth: Int,
    val outputHeight: Int,
    val usedSuperResNeural: Boolean,
    val usedNafnetNeural: Boolean,
    val usedRefinement: Boolean,
    val statusNote: String,
    val summaryLabel: String
)

/**
 * Motor determinístico de limpeza de CAPTURA ÚNICA (100% OpenCV nativo C++ / NEON).
 *
 * Delega a redução adaptativa de ruído (luma + croma guiado por bordas), supressão de
 * pixels quentes/mortos/impulsos cromáticos e nitidez soft-knee anti-serrilhado para
 * [PhotographicSignalProcessor], preservando a resolução nativa por padrão.
 */
object SingleShotAiCleanupEngine {

    private const val MAX_OUTPUT_DIM = 4608
    private const val FAST_UPSCALE_FACTOR = 1.5f

    suspend fun process(
        @Suppress("UNUSED_PARAMETER") context: Context,
        singleFrame: Bitmap,
        keepOriginalResolution: Boolean,
        applyHdrScape: Boolean,
        hdrScapeParams: HdrScapeParams,
        @Suppress("UNUSED_PARAMETER") autoDownloadAuthorized: Boolean = false,
        iso: Int? = null,
        exposureTimeNs: Long? = null,
        onProgress: (String) -> Unit = {}
    ): SingleShotCleanupResult {
        val nativeW = singleFrame.width
        val nativeH = singleFrame.height
        val stages = mutableListOf<String>()
        var usedRefinement = false

        var working: Bitmap = singleFrame.copy(Bitmap.Config.ARGB_8888, true)

        try {
            coroutineContext.ensureActive()

            val hasCv = OpenCvComputationalEngine.ensureInitialized()
            if (hasCv) {
                onProgress("Removendo ruído, pixels defeituosos e serrilhado...")
                val applied = PhotographicSignalProcessor.denoiseAndSuppressDefects(
                    bitmap = working,
                    hints = SignalCaptureHints(
                        iso = iso,
                        exposureTimeNs = exposureTimeNs,
                        alreadyMultiFrameFused = false
                    ),
                    applySharpen = !applyHdrScape,
                    sharpenStrength = 0.22f
                )
                if (applied) {
                    usedRefinement = true
                    stages.add("Limpeza adaptativa")
                }
            } else {
                onProgress("Refinando imagem...")
                stages.add("Captura única")
            }

            coroutineContext.ensureActive()

            // HDR Scape permanece completamente separado/opcional.
            if (applyHdrScape) {
                onProgress("Aplicando HDR Scape...")
                if (SnapseedHdrEngine.applyInPlace(working, hdrScapeParams)) {
                    stages.add("HDR-Scape")
                }
            }

            coroutineContext.ensureActive()

            if (keepOriginalResolution) {
                if (working.width != nativeW || working.height != nativeH) {
                    val resized = PhotographicSignalProcessor.resampleOnce(working, nativeW, nativeH)
                    if (resized !== working && !working.isRecycled) working.recycle()
                    working = resized
                }
                stages.add("Resolução nativa")
            } else {
                onProgress("Ampliando por interpolação (Lanczos-4)...")
                val maxSide = max(working.width, working.height)
                val targetMax = (maxSide * FAST_UPSCALE_FACTOR)
                    .roundToInt()
                    .coerceIn(maxSide, MAX_OUTPUT_DIM)
                if (targetMax > maxSide + 16) {
                    val scale = targetMax.toFloat() / maxSide.toFloat()
                    val tw = (working.width * scale).roundToInt().coerceAtLeast(nativeW)
                    val th = (working.height * scale).roundToInt().coerceAtLeast(nativeH)
                    val upscaled = PhotographicSignalProcessor.resampleOnce(working, tw, th)
                    if (upscaled !== working && !working.isRecycled) working.recycle()
                    working = upscaled
                }
                stages.add("Interpolação 1.5x")
            }

            val summary = if (stages.isEmpty()) "Captura única" else stages.joinToString(" → ")
            return SingleShotCleanupResult(
                bitmap = working,
                nativeWidth = nativeW,
                nativeHeight = nativeH,
                outputWidth = working.width,
                outputHeight = working.height,
                usedSuperResNeural = false,
                usedNafnetNeural = false,
                usedRefinement = usedRefinement,
                statusNote = "Processamento determinístico local concluído.",
                summaryLabel = summary
            )
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) {
                if (!working.isRecycled) working.recycle()
                throw t
            }
            if (working.isRecycled) {
                working = singleFrame.copy(Bitmap.Config.ARGB_8888, true)
            }
            return SingleShotCleanupResult(
                bitmap = working,
                nativeWidth = nativeW,
                nativeHeight = nativeH,
                outputWidth = working.width,
                outputHeight = working.height,
                usedSuperResNeural = false,
                usedNafnetNeural = false,
                usedRefinement = usedRefinement,
                statusNote = "Recuperação segura: ${t.message ?: "falha interna"}",
                summaryLabel = "Recuperado"
            )
        }
    }
}
