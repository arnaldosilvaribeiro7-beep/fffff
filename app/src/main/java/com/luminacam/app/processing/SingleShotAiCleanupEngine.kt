package com.luminacam.app.processing

import android.content.Context
import android.graphics.Bitmap
import com.luminacam.app.ai.ModelInstallState
import com.luminacam.app.ai.NeuralModelManager
import com.luminacam.app.ai.NeuralModelSpec
import kotlinx.coroutines.ensureActive
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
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
 * Motor dedicado "Limpeza IA — Processamento avançado" de CAPTURA ÚNICA.
 *
 * Ordem OBRIGATÓRIA e fixa:
 * 1. Captura única (nunca força rajada, bracketing ou alteração de ISO/obturador/EV)
 * 2. Super-Resolução existente (Real-ESRGAN-x4plus ONNX) — SEMPRE primeiro
 * 3. NAFNet-SIDD-width32 (ONNX tiled com padding múltiplo de 32) — sobre o bitmap da SR
 * 4. Refinamento final conservador (hot pixels, pixels de cor isolados e ruído cromático residual)
 * 5. Ajuste exato para o modo escolhido (Resolução original via Lanczos-4 ou Resolução ampliada)
 *
 * Totalmente independente do HDR Scape. Nunca simula inferência neural quando modelos não estão instalados.
 */
object SingleShotAiCleanupEngine {

    private const val MAX_OUTPUT_DIM = 4608

    suspend fun process(
        context: Context,
        singleFrame: Bitmap,
        keepOriginalResolution: Boolean,
        applyHdrScape: Boolean,
        hdrScapeParams: HdrScapeParams,
        autoDownloadAuthorized: Boolean = false,
        onProgress: (String) -> Unit = {}
    ): SingleShotCleanupResult {
        val nativeW = singleFrame.width
        val nativeH = singleFrame.height
        var usedSr = false
        var usedNafnet = false
        var usedRefinement = false
        val notes = mutableListOf<String>()
        val stages = mutableListOf<String>()

        var working: Bitmap = singleFrame.copy(Bitmap.Config.ARGB_8888, true)

        try {
            coroutineContext.ensureActive()

            // --- ETAPA 2 (OBRIGATÓRIA PRIMEIRO): Super-Resolução existente (Real-ESRGAN-x4plus) ---
            onProgress("Limpeza IA (1/4): verificando Real-ESRGAN-x4plus...")
            val srStatus = NeuralModelManager.ensureModelAvailable(
                context = context,
                spec = NeuralModelSpec.REAL_ESRGAN_X4PLUS,
                onProgress = { progress ->
                    val pct = if (progress.fraction >= 0f) " ${(progress.fraction * 100).toInt()}%" else ""
                    onProgress("Baixando Real-ESRGAN:$pct")
                },
                autoAuthorized = autoDownloadAuthorized,
                requireWifi = false
            )

            if (srStatus.installState == ModelInstallState.INSTALLED_READY) {
                onProgress("Limpeza IA (1/4): executando Real-ESRGAN-x4plus...")
                val srOut = try {
                    NeuralModelManager.runRealEsrganX4PlusTiled(
                        context = context,
                        source = working,
                        onProgress = { p ->
                            onProgress("Limpeza IA • Real-ESRGAN: ${(p * 100f).toInt()}%")
                        },
                        isCancelled = { false }
                    )
                } catch (_: OutOfMemoryError) {
                    System.gc()
                    null
                }
                coroutineContext.ensureActive()

                if (srOut != null) {
                    // Garante que nunca reduzimos abaixo da resolução original antes do NAFNet
                    val safeSr = if (srOut.width < nativeW || srOut.height < nativeH) {
                        resizeLanczos4Exact(srOut, nativeW, nativeH).also {
                            if (it !== srOut && !srOut.isRecycled) srOut.recycle()
                        }
                    } else {
                        srOut
                    }
                    if (safeSr !== working && !working.isRecycled) working.recycle()
                    working = safeSr
                    usedSr = true
                    stages.add("Real-ESRGAN")
                } else {
                    notes.add("Real-ESRGAN não pôde concluir (memória insuficiente ou falha ONNX).")
                }
            } else {
                notes.add("Real-ESRGAN não instalado — etapa neural de super-resolução ignorada.")
            }

            coroutineContext.ensureActive()

            // --- ETAPA 3 (APÓS SR): NAFNet-SIDD-width32 sobre o bitmap exato produzido pela SR ---
            onProgress("Limpeza IA (2/4): verificando NAFNet-SIDD-width32...")
            val nafnetStatus = NeuralModelManager.ensureModelAvailable(
                context = context,
                spec = NeuralModelSpec.NAFNET_SIDD_WIDTH32,
                onProgress = { progress ->
                    val pct = if (progress.fraction >= 0f) " ${(progress.fraction * 100).toInt()}%" else ""
                    onProgress("Baixando NAFNet:$pct")
                },
                autoAuthorized = autoDownloadAuthorized,
                requireWifi = false
            )

            if (nafnetStatus.installState == ModelInstallState.INSTALLED_READY) {
                onProgress("Limpeza IA (2/4): restaurando com NAFNet-SIDD-width32...")
                // Libera memória transitória antes de iniciar tiles em faixa (importante em 4 GB RAM)
                System.gc()
                val nafOut = try {
                    NeuralModelManager.runNafnetSiddWidth32Tiled(
                        context = context,
                        source = working,
                        onProgress = { p ->
                            onProgress("Limpeza IA • NAFNet: ${(p * 100f).toInt()}%")
                        },
                        isCancelled = { false }
                    )
                } catch (_: OutOfMemoryError) {
                    System.gc()
                    null
                }
                coroutineContext.ensureActive()

                if (nafOut != null) {
                    if (nafOut !== working && !working.isRecycled) working.recycle()
                    working = nafOut
                    usedNafnet = true
                    stages.add("NAFNet-SIDD-w32")
                } else {
                    notes.add("NAFNet-SIDD-width32 não pôde concluir (RAM livre insuficiente ou incompatibilidade ONNX).")
                }
            } else {
                notes.add("NAFNet-SIDD-width32 não instalado — baixe nas configurações de IA.")
            }

            coroutineContext.ensureActive()

            // --- ETAPA 4: Refinamento final conservador ---
            onProgress("Limpeza IA (3/4): refinando pixels quentes e croma...")
            val hotFixed = removeIsolatedHotAndChromaPixels(working)
            val chromaCleaned = OpenCvComputationalEngine.denoiseYCrCb(
                bitmap = working,
                lumaStrength = 0.0f, // Não suaviza textura de pele, olhos ou cabelo
                chromaStrength = if (usedNafnet) 0.16f else 0.38f
            )
            if (hotFixed || chromaCleaned) {
                usedRefinement = true
                stages.add("Refinamento")
            }

            // HDR Scape permanece completamente separado/opcional: se o usuário ligou ambos,
            // aplica apenas o tone mapping local CIE Lab de imagem única após a limpeza.
            if (applyHdrScape) {
                coroutineContext.ensureActive()
                onProgress("Aplicando HDR Scape (independente)...")
                if (SnapseedHdrEngine.applyInPlace(working, hdrScapeParams)) {
                    stages.add("HDR-Scape")
                }
            }

            coroutineContext.ensureActive()

            // --- ETAPA 5: Exportação conforme modo escolhido ---
            onProgress("Limpeza IA (4/4): preparando resolução final...")
            if (keepOriginalResolution) {
                if (working.width != nativeW || working.height != nativeH) {
                    val resized = resizeLanczos4Exact(working, nativeW, nativeH)
                    if (resized !== working && !working.isRecycled) working.recycle()
                    working = resized
                }
                stages.add("Resolução original")
            } else {
                // Modo ampliado: preserva a resolução superior gerada pela SR (cap seguro para RAM)
                val maxSide = max(working.width, working.height)
                if (maxSide > MAX_OUTPUT_DIM) {
                    val scale = MAX_OUTPUT_DIM.toFloat() / maxSide.toFloat()
                    val tw = (working.width * scale).roundToInt().coerceAtLeast(nativeW)
                    val th = (working.height * scale).roundToInt().coerceAtLeast(nativeH)
                    val capped = resizeLanczos4Exact(working, tw, th)
                    if (capped !== working && !working.isRecycled) working.recycle()
                    working = capped
                } else if (working.width < nativeW || working.height < nativeH) {
                    val restored = resizeLanczos4Exact(working, nativeW, nativeH)
                    if (restored !== working && !working.isRecycled) working.recycle()
                    working = restored
                }
                stages.add("Resolução ampliada")
            }

            val summary = if (stages.isEmpty()) "Captura única" else stages.joinToString(" → ")
            val noteText = notes.joinToString(" ")
            return SingleShotCleanupResult(
                bitmap = working,
                nativeWidth = nativeW,
                nativeHeight = nativeH,
                outputWidth = working.width,
                outputHeight = working.height,
                usedSuperResNeural = usedSr,
                usedNafnetNeural = usedNafnet,
                usedRefinement = usedRefinement,
                statusNote = noteText,
                summaryLabel = summary
            )
        } catch (t: Throwable) {
            // Recuperação segura: preserva o frame válido sem crashar a câmera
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
                usedSuperResNeural = usedSr,
                usedNafnetNeural = usedNafnet,
                usedRefinement = usedRefinement,
                statusNote = "Recuperação segura após erro: ${t.message ?: "falha interna"}",
                summaryLabel = "Recuperado"
            )
        }
    }

    /**
     * Filtro cirúrgico para remover apenas pixels quentes brancos isolados (hot pixels)
     * e pixels de cor anormais (impulso cromático isolado), sem borrar bordas reais,
     * olhos, fios de cabelo ou texturas finas de tecido/pele.
     *
     * Processa em faixas verticais de baixo uso de memória (seguro para 4 GB RAM).
     */
    private fun removeIsolatedHotAndChromaPixels(bitmap: Bitmap): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 3 || h < 3) return false

        val stripHeight = 256
        val prevRow = IntArray(w)
        val currRow = IntArray(w)
        val nextRow = IntArray(w)
        val nbLuma = IntArray(8)
        val nbR = IntArray(8)
        val nbG = IntArray(8)
        val nbB = IntArray(8)

        var yStart = 1
        while (yStart < h - 1) {
            val yEnd = min(yStart + stripHeight, h - 1)
            val rowsCount = yEnd - yStart
            val readTop = yStart - 1
            val readH = rowsCount + 2
            val stripBuf = IntArray(w * readH)
            bitmap.getPixels(stripBuf, 0, w, 0, readTop, w, readH)
            val outStrip = IntArray(w * rowsCount)
            System.arraycopy(stripBuf, w, outStrip, 0, w * rowsCount)

            for (sy in 0 until rowsCount) {
                val basePrev = sy * w
                val baseCurr = (sy + 1) * w
                val baseNext = (sy + 2) * w

                System.arraycopy(stripBuf, basePrev, prevRow, 0, w)
                System.arraycopy(stripBuf, baseCurr, currRow, 0, w)
                System.arraycopy(stripBuf, baseNext, nextRow, 0, w)

                for (x in 1 until w - 1) {
                    val p = currRow[x]
                    val r = (p shr 16) and 0xFF
                    val g = (p shr 8) and 0xFF
                    val b = p and 0xFF
                    val luma = (299 * r + 587 * g + 114 * b) / 1000

                    // Coleta os 8 vizinhos imediatos
                    val n0 = prevRow[x - 1]; val n1 = prevRow[x]; val n2 = prevRow[x + 1]
                    val n3 = currRow[x - 1];                      val n4 = currRow[x + 1]
                    val n5 = nextRow[x - 1]; val n6 = nextRow[x]; val n7 = nextRow[x + 1]

                    fillNeighborStats(0, n0, nbR, nbG, nbB, nbLuma)
                    fillNeighborStats(1, n1, nbR, nbG, nbB, nbLuma)
                    fillNeighborStats(2, n2, nbR, nbG, nbB, nbLuma)
                    fillNeighborStats(3, n3, nbR, nbG, nbB, nbLuma)
                    fillNeighborStats(4, n4, nbR, nbG, nbB, nbLuma)
                    fillNeighborStats(5, n5, nbR, nbG, nbB, nbLuma)
                    fillNeighborStats(6, n6, nbR, nbG, nbB, nbLuma)
                    fillNeighborStats(7, n7, nbR, nbG, nbB, nbLuma)

                    // Estatísticas robustas dos vizinhos (sem sort completo pesado)
                    var sumR = 0; var sumG = 0; var sumB = 0; var sumL = 0
                    var minL = 255; var maxL = 0
                    for (k in 0 until 8) {
                        val l = nbLuma[k]
                        sumR += nbR[k]
                        sumG += nbG[k]
                        sumB += nbB[k]
                        sumL += l
                        if (l < minL) minL = l
                        if (l > maxL) maxL = l
                    }
                    val avgR = sumR shr 3
                    val avgG = sumG shr 3
                    val avgB = sumB shr 3
                    val avgL = sumL shr 3
                    val spreadL = maxL - minL

                    // Hot white pixel isolado: muito acima do máximo de toda a vizinhança 3×3
                    val isHotWhite = (luma > maxL + 42) && (spreadL < 65) && (luma > 180)

                    // Pixel de cor isolado anormal (impulso RGB forte fora da vizinhança)
                    val colorDelta = abs(r - avgR) + abs(g - avgG) + abs(b - avgB)
                    val isIsolatedColorSpike = !isHotWhite &&
                        colorDelta > 115 &&
                        spreadL < 55 &&
                        abs(r - g) + abs(g - b) + abs(r - b) > 75 &&
                        abs(luma - avgL) > 26

                    if (isHotWhite || isIsolatedColorSpike) {
                        // Substitui pela média robusta dos vizinhos descartando o próprio pixel anômalo
                        outStrip[basePrev + x] = (0xFF shl 24) or (avgR shl 16) or (avgG shl 8) or avgB
                    }
                }
            }

            bitmap.setPixels(outStrip, 0, w, 0, yStart, w, rowsCount)
            yStart = yEnd
        }
        return true
    }

    private fun fillNeighborStats(
        index: Int,
        pixel: Int,
        nbR: IntArray,
        nbG: IntArray,
        nbB: IntArray,
        nbLuma: IntArray
    ) {
        val r = (pixel shr 16) and 0xFF
        val g = (pixel shr 8) and 0xFF
        val b = pixel and 0xFF
        nbR[index] = r
        nbG[index] = g
        nbB[index] = b
        nbLuma[index] = (299 * r + 587 * g + 114 * b) / 1000
    }

    /**
     * Redimensionamento exato de alta qualidade usando OpenCV INTER_LANCZOS4
     * (preserva nitidez e proporção exata ao retornar para a resolução original).
     */
    private fun resizeLanczos4Exact(source: Bitmap, targetW: Int, targetH: Int): Bitmap {
        if (source.width == targetW && source.height == targetH) return source
        if (OpenCvComputationalEngine.ensureInitialized()) {
            val srcMat = Mat()
            val dstMat = Mat()
            val out = try {
                Utils.bitmapToMat(source, srcMat)
                val interp = if (targetW < source.width || targetH < source.height) {
                    Imgproc.INTER_LANCZOS4
                } else {
                    Imgproc.INTER_LANCZOS4
                }
                Imgproc.resize(srcMat, dstMat, Size(targetW.toDouble(), targetH.toDouble()), 0.0, 0.0, interp)
                Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888).also {
                    Utils.matToBitmap(dstMat, it)
                }
            } catch (_: Throwable) {
                null
            } finally {
                runCatching { srcMat.release() }
                runCatching { dstMat.release() }
            }
            if (out != null) return out
        }
        return Bitmap.createScaledBitmap(source, targetW, targetH, true)
    }
}
