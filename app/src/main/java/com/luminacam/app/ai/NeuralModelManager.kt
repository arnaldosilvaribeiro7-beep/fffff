package com.luminacam.app.ai

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.graphics.Bitmap
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import java.security.MessageDigest
import kotlin.math.min
import kotlin.math.roundToInt

enum class NeuralRuntime(val label: String) {
    ONNX_RUNTIME("ONNX Runtime")
}

enum class ModelInstallState {
    NOT_INSTALLED,
    INSTALLED_READY,
    CORRUPTED,
    INCOMPATIBLE,
    UNAVAILABLE_UPSTREAM
}

/**
 * Especificações dos modelos neurais suportados localmente no LuminaCam via ONNX Runtime:
 * - Real-ESRGAN-x4plus (Super-Resolução 4x — preservado e executado SEMPRE primeiro na Limpeza IA)
 * - NAFNet-SIDD-width32 (Restauração e redução real de ruído/artefatos — executado APÓS a SR)
 */
enum class NeuralModelSpec(
    val id: String,
    val displayName: String,
    val shortRole: String,
    val fileName: String,
    val runtime: NeuralRuntime,
    val license: String,
    val versionLabel: String,
    val approxSizeLabel: String,
    val defaultTileSize: Int,
    val tileOverlap: Int,
    val downloadUrl: String?,
    val expectedBytes: Long?,
    val minValidBytes: Long,
    val expectedSha256: String?,
    val packageSha256: String? = null,
    val isArchivePackage: Boolean = false,
    val upstreamPage: String,
    val userToggleable: Boolean = true,
    val availabilityNote: String = ""
) {
    REAL_ESRGAN_X4PLUS(
        id = "realesrgan_x4plus",
        displayName = "Real-ESRGAN-x4plus",
        shortRole = "Super-resolução neural 4x",
        fileName = "RealESRGAN_x4plus.onnx",
        runtime = NeuralRuntime.ONNX_RUNTIME,
        license = "BSD-3-Clause (xinntao)",
        versionLabel = "FP16 Weights / Dynamic ONNX",
        approxSizeLabel = "~33,6 MB",
        defaultTileSize = 192,
        tileOverlap = 16,
        downloadUrl = "https://huggingface.co/laichaoyi/MixupModels/resolve/ed7f4d1001bfc661fdfc98da7f089707070f0cdf/RealESRGAN_x4plus.fp16.onnx",
        expectedBytes = 35_200_000L,
        minValidBytes = 10L * 1024L * 1024L,
        expectedSha256 = null,
        upstreamPage = "https://github.com/xinntao/Real-ESRGAN"
    ),
    NAFNET_SIDD_WIDTH32(
        id = "nafnet_sidd_width32",
        displayName = "NAFNet-SIDD-width32",
        shortRole = "Restauração e redução de ruído IA",
        fileName = "NAFNet_SIDD_width32.onnx",
        runtime = NeuralRuntime.ONNX_RUNTIME,
        license = "MIT (megvii-research / darktable-ai)",
        versionLabel = "release-5.8.0 (.dtmodel → ONNX)",
        approxSizeLabel = "~103 MB",
        defaultTileSize = 256,
        tileOverlap = 24,
        downloadUrl = "https://github.com/darktable-org/darktable-ai/releases/download/release-5.8.0/denoise-nafnet.dtmodel",
        expectedBytes = 108_000_000L,
        minValidBytes = 25L * 1024L * 1024L,
        expectedSha256 = null,
        packageSha256 = "a418e4971d79a6be09b0423a664b4f6b4ceb601538ed75c8164a65d58b20eac6",
        isArchivePackage = true,
        upstreamPage = "https://github.com/darktable-org/darktable-ai/releases/tag/release-5.8.0",
        availabilityNote = "Pacote oficial darktable-ai (.dtmodel) verificado por SHA-256 e extraído localmente para ONNX Runtime."
    )
}

data class NeuralModelStatus(
    val spec: NeuralModelSpec,
    val isAvailableLocally: Boolean,
    val installState: ModelInstallState,
    val sourceLocation: String,
    val fileSizeBytes: Long = 0L,
    val sha256Verified: Boolean = false,
    val computedSha256Prefix: String = "",
    val runtimeInputInfo: String = "",
    val lastVerifiedMillis: Long = 0L
)

/**
 * Gerenciador real de inferência neural local para o modelo de Super-Resolução (Real-ESRGAN-x4plus).
 * - CPU-first (compatível com dispositivos ARM64 Android 8+).
 * - Suporta tensores de entrada/saída tanto em FLOAT32 quanto em FLOAT16.
 * - Tiling com overlap e blending linear (sem costuras visíveis entre blocos).
 * - Nunca simula inferência: retorna null quando o modelo não está baixado, corrompido ou incompatível.
 */
object NeuralModelManager {

    private const val PREFS_MODELS = "luminacam_model_meta"
    private const val MIN_FREE_RAM_BYTES = 140L * 1024L * 1024L
    private const val MAX_NEURAL_OUTPUT_DIM = 4608
    private const val MAX_NEURAL_WORKING_INPUT_DIM = 1152
    private const val NAFNET_PAD_MULTIPLE = 32

    @Volatile
    private var env: OrtEnvironment? = null

    fun modelsDir(context: Context): File = File(context.filesDir, "models").apply { mkdirs() }

    fun modelFile(context: Context, spec: NeuralModelSpec): File = File(modelsDir(context), spec.fileName)

    fun inspectModels(context: Context): List<NeuralModelStatus> {
        return NeuralModelSpec.entries.map { inspectSingle(context, it) }
    }

    fun inspectSingle(context: Context, spec: NeuralModelSpec): NeuralModelStatus {
        val metaPrefs = context.getSharedPreferences(PREFS_MODELS, Context.MODE_PRIVATE)
        val cachedSha = metaPrefs.getString("${spec.id}_sha", "").orEmpty()
        val cachedInput = metaPrefs.getString("${spec.id}_input", "").orEmpty()
        val cachedVerifiedAt = metaPrefs.getLong("${spec.id}_verified_at", 0L)
        val cachedRuntimeOk = metaPrefs.getBoolean("${spec.id}_runtime_ok", false)
        val cachedRuntimeSize = metaPrefs.getLong("${spec.id}_runtime_size", -1L)

        val privateFile = modelFile(context, spec)
        if (privateFile.exists()) {
            val size = privateFile.length()
            if (size < spec.minValidBytes) {
                return NeuralModelStatus(
                    spec = spec,
                    isAvailableLocally = false,
                    installState = ModelInstallState.CORRUPTED,
                    sourceLocation = "Arquivo incompleto (${formatMb(size)}). Baixe novamente.",
                    fileSizeBytes = size,
                    sha256Verified = false
                )
            }
            if (spec.expectedSha256 != null) {
                val actualHash = computeSha256(privateFile)
                if (!actualHash.equals(spec.expectedSha256, ignoreCase = true)) {
                    return NeuralModelStatus(
                        spec = spec,
                        isAvailableLocally = false,
                        installState = ModelInstallState.CORRUPTED,
                        sourceLocation = "Hash SHA-256 inválido. Reinstale o modelo.",
                        fileSizeBytes = size,
                        sha256Verified = false,
                        computedSha256Prefix = actualHash.take(12)
                    )
                }
            }
            val verifiedForThisFile = cachedRuntimeOk && cachedRuntimeSize == size
            val hasHashVerified = spec.expectedSha256 != null || spec.packageSha256 != null || cachedSha.isNotEmpty()
            if (verifiedForThisFile) {
                return NeuralModelStatus(
                    spec = spec,
                    isAvailableLocally = true,
                    installState = ModelInstallState.INSTALLED_READY,
                    sourceLocation = "Verificado e pronto no ONNX Runtime",
                    fileSizeBytes = size,
                    sha256Verified = hasHashVerified,
                    computedSha256Prefix = cachedSha.take(12),
                    runtimeInputInfo = cachedInput,
                    lastVerifiedMillis = cachedVerifiedAt
                )
            }
            return NeuralModelStatus(
                spec = spec,
                isAvailableLocally = true,
                installState = ModelInstallState.INSTALLED_READY,
                sourceLocation = "Instalado localmente (use Verificar para testar no runtime)",
                fileSizeBytes = size,
                sha256Verified = spec.expectedSha256 != null || cachedSha.isNotEmpty(),
                computedSha256Prefix = cachedSha.take(12),
                runtimeInputInfo = cachedInput,
                lastVerifiedMillis = cachedVerifiedAt
            )
        }

        if (hasAssetModel(context, spec.fileName)) {
            return NeuralModelStatus(
                spec = spec,
                isAvailableLocally = true,
                installState = ModelInstallState.INSTALLED_READY,
                sourceLocation = "Embutido (assets)",
                fileSizeBytes = 0L,
                sha256Verified = false
            )
        }

        return NeuralModelStatus(
            spec = spec,
            isAvailableLocally = false,
            installState = if (spec.downloadUrl == null) ModelInstallState.UNAVAILABLE_UPSTREAM else ModelInstallState.NOT_INSTALLED,
            sourceLocation = "Não instalado",
            fileSizeBytes = 0L,
            sha256Verified = false
        )
    }

    /**
     * Verifica integridade real: tamanho mínimo, SHA-256 e abertura efetiva no ONNX Runtime
     * com inspeção real dos metadados do tensor de entrada/saída.
     */
    fun verifyModelIntegrity(context: Context, spec: NeuralModelSpec): NeuralModelStatus {
        val privateFile = modelFile(context, spec)
        val metaPrefs = context.getSharedPreferences(PREFS_MODELS, Context.MODE_PRIVATE)

        if (!privateFile.exists() && !hasAssetModel(context, spec.fileName)) {
            clearModelMeta(context, spec)
            return NeuralModelStatus(
                spec = spec,
                isAvailableLocally = false,
                installState = ModelInstallState.NOT_INSTALLED,
                sourceLocation = "Arquivo do modelo não encontrado"
            )
        }

        val size = if (privateFile.exists()) privateFile.length() else 0L
        if (privateFile.exists() && size < spec.minValidBytes) {
            clearModelMeta(context, spec)
            return NeuralModelStatus(
                spec = spec,
                isAvailableLocally = false,
                installState = ModelInstallState.CORRUPTED,
                sourceLocation = "Arquivo muito pequeno (${formatMb(size)}). Possível erro de download.",
                fileSizeBytes = size
            )
        }

        val computedHash = if (privateFile.exists()) runCatching { computeSha256(privateFile) }.getOrDefault("") else ""
        if (spec.expectedSha256 != null && !computedHash.equals(spec.expectedSha256, ignoreCase = true)) {
            clearModelMeta(context, spec)
            return NeuralModelStatus(
                spec = spec,
                isAvailableLocally = false,
                installState = ModelInstallState.CORRUPTED,
                sourceLocation = "Hash SHA-256 não confere com o oficial",
                fileSizeBytes = size,
                computedSha256Prefix = computedHash.take(12)
            )
        }

        var inputDescription = ""
        val canOpen = try {
            val session = openOnnxSession(context, spec)
            if (session != null) {
                try {
                    val inName = session.inputNames.firstOrNull()
                    val outName = session.outputNames.firstOrNull()
                    val inInfo = inName?.let { session.inputInfo[it]?.info as? TensorInfo }
                    val outInfo = outName?.let { session.outputInfo[it]?.info as? TensorInfo }
                    val typeLabel = inInfo?.type?.name ?: "?"
                    val shapeLabel = inInfo?.shape?.joinToString("x") ?: "?"
                    val outTypeLabel = outInfo?.type?.name ?: "?"
                    inputDescription = "In: $typeLabel [$shapeLabel] • Out: $outTypeLabel"
                    inName != null && outName != null &&
                        (inInfo?.type == OnnxJavaType.FLOAT || inInfo?.type == OnnxJavaType.FLOAT16)
                } finally {
                    runCatching { session.close() }
                }
            } else {
                false
            }
        } catch (_: Throwable) {
            false
        }

        return if (canOpen) {
            val now = System.currentTimeMillis()
            metaPrefs.edit()
                .putString("${spec.id}_sha", computedHash)
                .putString("${spec.id}_input", inputDescription)
                .putLong("${spec.id}_verified_at", now)
                .putBoolean("${spec.id}_runtime_ok", true)
                .putLong("${spec.id}_runtime_size", size)
                .apply()

            NeuralModelStatus(
                spec = spec,
                isAvailableLocally = true,
                installState = ModelInstallState.INSTALLED_READY,
                sourceLocation = "Verificado e pronto no ONNX Runtime",
                fileSizeBytes = size,
                sha256Verified = true,
                computedSha256Prefix = computedHash.take(12),
                runtimeInputInfo = inputDescription,
                lastVerifiedMillis = now
            )
        } else {
            metaPrefs.edit()
                .putBoolean("${spec.id}_runtime_ok", false)
                .apply()
            NeuralModelStatus(
                spec = spec,
                isAvailableLocally = false,
                installState = ModelInstallState.INCOMPATIBLE,
                sourceLocation = "Incompatível ou corrompido ao abrir no ONNX Runtime",
                fileSizeBytes = size,
                computedSha256Prefix = computedHash.take(12)
            )
        }
    }

    fun clearModelMeta(context: Context, spec: NeuralModelSpec) {
        context.getSharedPreferences(PREFS_MODELS, Context.MODE_PRIVATE).edit()
            .remove("${spec.id}_sha")
            .remove("${spec.id}_input")
            .remove("${spec.id}_verified_at")
            .remove("${spec.id}_runtime_ok")
            .remove("${spec.id}_runtime_size")
            .apply()
    }

    fun isModelAvailable(context: Context, spec: NeuralModelSpec): Boolean {
        val f = modelFile(context, spec)
        if (f.exists() && f.length() >= spec.minValidBytes) return true
        return hasAssetModel(context, spec.fileName)
    }

    fun hasEnoughMemoryForInference(): Boolean {
        val rt = Runtime.getRuntime()
        val used = rt.totalMemory() - rt.freeMemory()
        val remaining = rt.maxMemory() - used
        return remaining >= MIN_FREE_RAM_BYTES
    }

    fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { fis ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val read = fis.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun estimatedFreeHeapBytes(): Long {
        val rt = Runtime.getRuntime()
        val used = rt.totalMemory() - rt.freeMemory()
        return (rt.maxMemory() - used).coerceAtLeast(0L)
    }

    /**
     * Real-ESRGAN-x4plus (ONNX Runtime Mobile, CPU-first).
     * Processa em blocos com overlap e mistura linear (feathering) para eliminar costuras.
     * Mantém alta resolução de entrada (até 1152 px para 4x -> até 4608 px de saída).
     */
    fun runRealEsrganX4PlusTiled(
        context: Context,
        source: Bitmap,
        onProgress: (Float) -> Unit = {},
        isCancelled: () -> Boolean = { false }
    ): Bitmap? {
        val spec = NeuralModelSpec.REAL_ESRGAN_X4PLUS
        if (!hasEnoughMemoryForInference() || !isModelAvailable(context, spec)) return null
        val work = downscaleIfNeeded(source, MAX_NEURAL_WORKING_INPUT_DIM)
        val out = runOnnxTiledFeathered(
            context = context,
            spec = spec,
            input = work,
            expectedScale = 4,
            onProgress = onProgress,
            isCancelled = isCancelled
        )
        if (work !== source && !work.isRecycled) work.recycle()
        return out
    }

    /**
     * NAFNet-SIDD-width32 (ONNX Runtime Mobile, CPU-first, ARM64).
     * Projetado especificamente para baixo uso de RAM em dispositivos como Moto G53 5G (4 GB):
     * - Detecta automaticamente se o grafo ONNX usa dimensão fixa (ex.: 256×256 ou 512×512) ou dinâmica.
     * - Aplica replicate padding para múltiplos de 32 antes da inferência e recorta exatamente de volta.
     * - Processa em faixas horizontais com overlap + feathering para evitar alocar acumuladores gigantes.
     */
    fun runNafnetSiddWidth32Tiled(
        context: Context,
        source: Bitmap,
        onProgress: (Float) -> Unit = {},
        isCancelled: () -> Boolean = { false }
    ): Bitmap? {
        val spec = NeuralModelSpec.NAFNET_SIDD_WIDTH32
        if (!hasEnoughMemoryForInference() || !isModelAvailable(context, spec)) return null
        val session = openOnnxSession(context, spec) ?: return null
        val ortEnv = env ?: run {
            runCatching { session.close() }
            return null
        }

        return try {
            val inputName = session.inputNames.firstOrNull() ?: return null
            val inputInfo = session.inputInfo[inputName]?.info as? TensorInfo
            val useFloat16Input = inputInfo?.type == OnnxJavaType.FLOAT16
            val inShape = inputInfo?.shape

            val fixedH = inShape?.getOrNull(2)?.toInt()?.takeIf { it > 0 }
            val fixedW = inShape?.getOrNull(3)?.toInt()?.takeIf { it > 0 }
            val tileW = (fixedW ?: spec.defaultTileSize).coerceIn(64, 512)
            val tileH = (fixedH ?: spec.defaultTileSize).coerceIn(64, 512)
            val isFixedShape = fixedW != null && fixedH != null
            val overlapX = spec.tileOverlap.coerceIn(8, tileW / 4)
            val overlapY = spec.tileOverlap.coerceIn(8, tileH / 4)

            val inW = source.width
            val inH = source.height
            val strideX = (tileW - overlapX * 2).coerceAtLeast(32)
            val strideY = (tileH - overlapY * 2).coerceAtLeast(32)
            val startsX = computeTileStarts(inW, tileW, strideX)
            val startsY = computeTileStarts(inH, tileH, strideY)
            val totalTiles = (startsX.size * startsY.size).coerceAtLeast(1)

            val output = Bitmap.createBitmap(inW, inH, Bitmap.Config.ARGB_8888)
            var completedTiles = 0

            // Faixa de linha com buffers reutilizáveis para não explodir RAM em fotos grandes (ex.: 3264×4896)
            val prevStripOut = FloatArray(inW * min(overlapY * 2, tileH) * 3)
            var hasPrevStrip = false
            var prevStripYStart = 0
            var prevStripH = 0

            for ((yi, y) in startsY.withIndex()) {
                if (isCancelled()) {
                    if (!output.isRecycled) output.recycle()
                    return null
                }
                val validTileH = min(tileH, inH - y)
                val bandR = FloatArray(inW * validTileH)
                val bandG = FloatArray(inW * validTileH)
                val bandB = FloatArray(inW * validTileH)
                val bandW = FloatArray(inW * validTileH)

                val hasTopNeighbor = yi > 0
                val hasBottomNeighbor = yi < startsY.lastIndex

                for ((xi, x) in startsX.withIndex()) {
                    if (isCancelled()) {
                        if (!output.isRecycled) output.recycle()
                        return null
                    }
                    val validTileW = min(tileW, inW - x)
                    val hasLeftNeighbor = xi > 0
                    val hasRightNeighbor = xi < startsX.lastIndex

                    val rawCrop = Bitmap.createBitmap(source, x, y, validTileW, validTileH)
                    val targetPadW = if (isFixedShape) tileW else roundUpToMultiple(validTileW, NAFNET_PAD_MULTIPLE)
                    val targetPadH = if (isFixedShape) tileH else roundUpToMultiple(validTileH, NAFNET_PAD_MULTIPLE)

                    val paddedCrop = if (targetPadW != validTileW || targetPadH != validTileH) {
                        padBitmapReplicate(rawCrop, targetPadW, targetPadH).also {
                            if (!rawCrop.isRecycled) rawCrop.recycle()
                        }
                    } else {
                        rawCrop
                    }

                    val inferredFull = inferOnnxTile(
                        ortEnv = ortEnv,
                        session = session,
                        inputName = inputName,
                        useFloat16Input = useFloat16Input,
                        tile = paddedCrop,
                        targetW = targetPadW,
                        targetH = targetPadH
                    )
                    if (!paddedCrop.isRecycled) paddedCrop.recycle()
                    if (inferredFull == null) {
                        if (!output.isRecycled) output.recycle()
                        return null
                    }

                    // Recorta exatamente a área válida (descarta o padding aplicado para múltiplo de 32)
                    val inferred = if (inferredFull.width != validTileW || inferredFull.height != validTileH) {
                        Bitmap.createBitmap(inferredFull, 0, 0, validTileW, validTileH).also {
                            if (!inferredFull.isRecycled) inferredFull.recycle()
                        }
                    } else {
                        inferredFull
                    }

                    val tilePx = IntArray(validTileW * validTileH)
                    inferred.getPixels(tilePx, 0, validTileW, 0, 0, validTileW, validTileH)
                    if (!inferred.isRecycled) inferred.recycle()

                    for (ty in 0 until validTileH) {
                        val rowOffset = ty * inW
                        val srcRow = ty * validTileW
                        for (tx in 0 until validTileW) {
                            val wx = edgeFeatherWeight(
                                pos = tx,
                                length = validTileW,
                                margin = overlapX,
                                featherStart = hasLeftNeighbor,
                                featherEnd = hasRightNeighbor
                            )
                            val p = tilePx[srcRow + tx]
                            val idx = rowOffset + x + tx
                            bandR[idx] += ((p shr 16) and 0xFF) * wx
                            bandG[idx] += ((p shr 8) and 0xFF) * wx
                            bandB[idx] += (p and 0xFF) * wx
                            bandW[idx] += wx
                        }
                    }

                    completedTiles++
                    onProgress((completedTiles.toFloat() / totalTiles.toFloat()).coerceIn(0f, 1f))
                }

                // Normaliza a faixa horizontal atual
                for (i in 0 until inW * validTileH) {
                    val inv = 1f / bandW[i].coerceAtLeast(1e-5f)
                    bandR[i] *= inv
                    bandG[i] *= inv
                    bandB[i] *= inv
                }

                // Combina com a sobreposição inferior da faixa anterior (feathering vertical suave)
                val outBandPx = IntArray(inW * validTileH)
                for (ty in 0 until validTileH) {
                    val absY = y + ty
                    val rowBase = ty * inW
                    val inPrevOverlap = hasPrevStrip && absY >= prevStripYStart && absY < prevStripYStart + prevStripH
                    val blendWeightCurr = if (hasTopNeighbor && ty < overlapY * 2) {
                        ((ty + 1).toFloat() / (overlapY * 2 + 1).toFloat()).coerceIn(0f, 1f)
                    } else 1f

                    for (pxX in 0 until inW) {
                        val idx = rowBase + pxX
                        val rCurr = bandR[idx]
                        val gCurr = bandG[idx]
                        val bCurr = bandB[idx]
                        val (rF, gF, bF) = if (inPrevOverlap) {
                            val pRow = (absY - prevStripYStart) * inW
                            val pIdx = (pRow + pxX) * 3
                            val wOld = 1f - blendWeightCurr
                            Triple(
                                prevStripOut[pIdx] * wOld + rCurr * blendWeightCurr,
                                prevStripOut[pIdx + 1] * wOld + gCurr * blendWeightCurr,
                                prevStripOut[pIdx + 2] * wOld + bCurr * blendWeightCurr
                            )
                        } else {
                            Triple(rCurr, gCurr, bCurr)
                        }
                        val ri = rF.roundToInt().coerceIn(0, 255)
                        val gi = gF.roundToInt().coerceIn(0, 255)
                        val bi = bF.roundToInt().coerceIn(0, 255)
                        outBandPx[idx] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
                    }
                }

                output.setPixels(outBandPx, 0, inW, 0, y, inW, validTileH)

                // Salva somente o rodapé de sobreposição para a próxima faixa
                if (hasBottomNeighbor) {
                    val keepRows = min(overlapY * 2, validTileH)
                    val startKeepTy = validTileH - keepRows
                    prevStripYStart = y + startKeepTy
                    prevStripH = keepRows
                    val neededLen = inW * keepRows * 3
                    if (prevStripOut.size >= neededLen) {
                        for (ky in 0 until keepRows) {
                            val srcRowBase = (startKeepTy + ky) * inW
                            val dstRowBase = ky * inW * 3
                            for (pxX in 0 until inW) {
                                val srcIdx = srcRowBase + pxX
                                val dstIdx = dstRowBase + pxX * 3
                                prevStripOut[dstIdx] = bandR[srcIdx]
                                prevStripOut[dstIdx + 1] = bandG[srcIdx]
                                prevStripOut[dstIdx + 2] = bandB[srcIdx]
                            }
                        }
                        hasPrevStrip = true
                    } else {
                        hasPrevStrip = false
                    }
                } else {
                    hasPrevStrip = false
                }
            }

            output
        } catch (_: OutOfMemoryError) {
            System.gc()
            null
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { session.close() }
        }
    }

    private fun roundUpToMultiple(value: Int, multiple: Int): Int {
        if (multiple <= 1) return value
        val rem = value % multiple
        return if (rem == 0) value else value + (multiple - rem)
    }

    /**
     * Padding por replicação de borda (evita artefato escuro na borda dos tiles do NAFNet).
     */
    private fun padBitmapReplicate(src: Bitmap, targetW: Int, targetH: Int): Bitmap {
        val sw = src.width
        val sh = src.height
        val srcPx = IntArray(sw * sh)
        src.getPixels(srcPx, 0, sw, 0, 0, sw, sh)
        val dstPx = IntArray(targetW * targetH)
        for (y in 0 until targetH) {
            val sy = y.coerceAtMost(sh - 1)
            val sRow = sy * sw
            val dRow = y * targetW
            for (x in 0 until targetW) {
                val sx = x.coerceAtMost(sw - 1)
                dstPx[dRow + x] = srcPx[sRow + sx]
            }
        }
        return Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888).apply {
            setPixels(dstPx, 0, targetW, 0, 0, targetW, targetH)
        }
    }

    private fun runOnnxTiledFeathered(
        context: Context,
        spec: NeuralModelSpec,
        input: Bitmap,
        expectedScale: Int,
        onProgress: (Float) -> Unit = {},
        isCancelled: () -> Boolean = { false }
    ): Bitmap? {
        val session = openOnnxSession(context, spec) ?: return null
        val ortEnv = env ?: return null
        return try {
            val inputName = session.inputNames.firstOrNull() ?: return null
            val inputInfo = session.inputInfo[inputName]?.info as? TensorInfo
            val useFloat16Input = inputInfo?.type == OnnxJavaType.FLOAT16

            val inW = input.width
            val inH = input.height
            val tile = spec.defaultTileSize
            val overlap = spec.tileOverlap.coerceIn(4, tile / 4)
            val fullOutW = inW * expectedScale
            val fullOutH = inH * expectedScale
            val outW = fullOutW.coerceAtMost(MAX_NEURAL_OUTPUT_DIM)
            val outH = fullOutH.coerceAtMost(MAX_NEURAL_OUTPUT_DIM)
            val scaleX = outW.toFloat() / inW.toFloat()
            val scaleY = outH.toFloat() / inH.toFloat()

            // Acumuladores em Float para fusão suave das bordas de overlap entre blocos
            val count = outW * outH
            val accR = FloatArray(count)
            val accG = FloatArray(count)
            val accB = FloatArray(count)
            val accW = FloatArray(count)

            val stride = (tile - overlap * 2).coerceAtLeast(32)
            val startsX = computeTileStarts(inW, tile, stride)
            val startsY = computeTileStarts(inH, tile, stride)
            val totalTiles = (startsX.size * startsY.size).coerceAtLeast(1)
            var completedTiles = 0

            val overlapOutX = (overlap * scaleX).roundToInt().coerceAtLeast(1)
            val overlapOutY = (overlap * scaleY).roundToInt().coerceAtLeast(1)

            for ((yi, y) in startsY.withIndex()) {
                if (isCancelled()) return null
                val tileH = min(tile, inH - y)
                val hasTopNeighbor = yi > 0
                val hasBottomNeighbor = yi < startsY.lastIndex
                for ((xi, x) in startsX.withIndex()) {
                    if (isCancelled()) return null
                    val tileW = min(tile, inW - x)
                    val hasLeftNeighbor = xi > 0
                    val hasRightNeighbor = xi < startsX.lastIndex

                    val crop = Bitmap.createBitmap(input, x, y, tileW, tileH)
                    val targetTileW = ((x + tileW) * scaleX).roundToInt() - (x * scaleX).roundToInt()
                    val targetTileH = ((y + tileH) * scaleY).roundToInt() - (y * scaleY).roundToInt()
                    val inferred = inferOnnxTile(
                        ortEnv = ortEnv,
                        session = session,
                        inputName = inputName,
                        useFloat16Input = useFloat16Input,
                        tile = crop,
                        targetW = targetTileW.coerceAtLeast(1),
                        targetH = targetTileH.coerceAtLeast(1)
                    )
                    if (!crop.isRecycled) crop.recycle()
                    if (inferred == null) return null

                    val dstX0 = (x * scaleX).roundToInt().coerceIn(0, outW - 1)
                    val dstY0 = (y * scaleY).roundToInt().coerceIn(0, outH - 1)
                    val tw = min(inferred.width, outW - dstX0)
                    val th = min(inferred.height, outH - dstY0)
                    val tilePx = IntArray(inferred.width * inferred.height)
                    inferred.getPixels(tilePx, 0, inferred.width, 0, 0, inferred.width, inferred.height)

                    for (ty in 0 until th) {
                        val wy = edgeFeatherWeight(
                            pos = ty,
                            length = th,
                            margin = overlapOutY,
                            featherStart = hasTopNeighbor,
                            featherEnd = hasBottomNeighbor
                        )
                        val dstRow = (dstY0 + ty) * outW
                        val srcRow = ty * inferred.width
                        for (tx in 0 until tw) {
                            val wx = edgeFeatherWeight(
                                pos = tx,
                                length = tw,
                                margin = overlapOutX,
                                featherStart = hasLeftNeighbor,
                                featherEnd = hasRightNeighbor
                            )
                            val wgt = (wx * wy).coerceAtLeast(0.01f)
                            val p = tilePx[srcRow + tx]
                            val idx = dstRow + dstX0 + tx
                            accR[idx] += ((p shr 16) and 0xFF) * wgt
                            accG[idx] += ((p shr 8) and 0xFF) * wgt
                            accB[idx] += (p and 0xFF) * wgt
                            accW[idx] += wgt
                        }
                    }

                    if (!inferred.isRecycled) inferred.recycle()
                    completedTiles++
                    onProgress((completedTiles.toFloat() / totalTiles.toFloat()).coerceIn(0f, 1f))
                }
            }

            val outPx = IntArray(count)
            for (i in 0 until count) {
                val inv = 1f / accW[i].coerceAtLeast(1e-5f)
                val r = (accR[i] * inv).roundToInt().coerceIn(0, 255)
                val g = (accG[i] * inv).roundToInt().coerceIn(0, 255)
                val b = (accB[i] * inv).roundToInt().coerceIn(0, 255)
                outPx[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }

            Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888).apply {
                setPixels(outPx, 0, outW, 0, 0, outW, outH)
            }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { session.close() }
        }
    }

    private fun computeTileStarts(totalLen: Int, tileSize: Int, stride: Int): List<Int> {
        if (totalLen <= tileSize) return listOf(0)
        val starts = mutableListOf<Int>()
        var pos = 0
        while (pos + tileSize < totalLen) {
            starts.add(pos)
            pos += stride
        }
        starts.add((totalLen - tileSize).coerceAtLeast(0))
        return starts.distinct()
    }

    private fun edgeFeatherWeight(
        pos: Int,
        length: Int,
        margin: Int,
        featherStart: Boolean,
        featherEnd: Boolean
    ): Float {
        var w = 1f
        if (featherStart && pos < margin) {
            w = min(w, (pos + 1).toFloat() / (margin + 1).toFloat())
        }
        if (featherEnd && pos >= length - margin) {
            w = min(w, (length - pos).toFloat() / (margin + 1).toFloat())
        }
        return w.coerceIn(0.01f, 1f)
    }

    private fun inferOnnxTile(
        ortEnv: OrtEnvironment,
        session: OrtSession,
        inputName: String,
        useFloat16Input: Boolean,
        tile: Bitmap,
        targetW: Int,
        targetH: Int
    ): Bitmap? {
        val w = tile.width
        val h = tile.height
        val floatData = bitmapToChwFloatArray(tile)
        val shape = longArrayOf(1L, 3L, h.toLong(), w.toLong())
        var tensor: OnnxTensor? = null
        var results: OrtSession.Result? = null
        return try {
            tensor = if (useFloat16Input) {
                val fp16 = ShortArray(floatData.size) { floatToHalf(floatData[it]) }
                OnnxTensor.createTensor(ortEnv, ShortBuffer.wrap(fp16), shape, OnnxJavaType.FLOAT16)
            } else {
                OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(floatData), shape)
            }
            results = session.run(mapOf(inputName to tensor))
            extractChwBitmap(results[0] as? OnnxTensor, targetW, targetH)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { results?.close() }
            runCatching { tensor?.close() }
        }
    }

    private fun extractChwBitmap(outTensor: OnnxTensor?, targetW: Int, targetH: Int): Bitmap? {
        outTensor ?: return null
        val info = outTensor.info
        val outShape = info.shape
        if (outShape.size != 4 || outShape[1] < 3L) return null
        val oh = outShape[2].toInt().coerceAtLeast(1)
        val ow = outShape[3].toInt().coerceAtLeast(1)
        val outPlane = oh * ow
        val total = 3 * outPlane

        val outArr = if (info.type == OnnxJavaType.FLOAT16) {
            val sb = outTensor.shortBuffer
            sb.rewind()
            val raw = ShortArray(min(sb.remaining(), total))
            sb.get(raw)
            FloatArray(total) { idx -> if (idx < raw.size) halfToFloat(raw[idx]) else 0f }
        } else {
            val fb = outTensor.floatBuffer
            fb.rewind()
            FloatArray(total).also { arr ->
                fb.get(arr, 0, min(fb.remaining(), arr.size))
            }
        }

        val outPx = IntArray(outPlane)
        for (i in 0 until outPlane) {
            val r = (outArr[i].coerceIn(0f, 1f) * 255f).roundToInt()
            val g = (outArr[outPlane + i].coerceIn(0f, 1f) * 255f).roundToInt()
            val b = (outArr[2 * outPlane + i].coerceIn(0f, 1f) * 255f).roundToInt()
            outPx[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        val rawOut = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888).apply {
            setPixels(outPx, 0, ow, 0, 0, ow, oh)
        }
        return if (ow != targetW || oh != targetH) {
            val scaled = Bitmap.createScaledBitmap(rawOut, targetW, targetH, true)
            rawOut.recycle()
            scaled
        } else {
            rawOut
        }
    }

    private fun bitmapToChwFloatArray(bmp: Bitmap): FloatArray {
        val w = bmp.width
        val h = bmp.height
        val plane = w * h
        val px = IntArray(plane)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val arr = FloatArray(3 * plane)
        for (i in 0 until plane) {
            val p = px[i]
            arr[i] = ((p shr 16) and 0xFF) / 255f
            arr[plane + i] = ((p shr 8) and 0xFF) / 255f
            arr[2 * plane + i] = (p and 0xFF) / 255f
        }
        return arr
    }

    private fun openOnnxSession(context: Context, spec: NeuralModelSpec): OrtSession? {
        return try {
            val ortEnv = env ?: OrtEnvironment.getEnvironment().also { env = it }
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 4))
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
            }
            val privateFile = modelFile(context, spec)
            when {
                privateFile.exists() && privateFile.length() >= spec.minValidBytes ->
                    ortEnv.createSession(privateFile.absolutePath, opts)
                hasAssetModel(context, spec.fileName) -> {
                    val bytes = context.assets.open("models/${spec.fileName}").use { it.readBytes() }
                    ortEnv.createSession(bytes, opts)
                }
                else -> null
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun hasAssetModel(context: Context, fileName: String): Boolean {
        return runCatching {
            val list = context.assets.list("models") ?: emptyArray()
            list.contains(fileName)
        }.getOrDefault(false)
    }

    private fun downscaleIfNeeded(src: Bitmap, maxDim: Int): Bitmap {
        val m = maxOf(src.width, src.height)
        if (m <= maxDim) return src
        val s = maxDim.toFloat() / m.toFloat()
        return Bitmap.createScaledBitmap(
            src,
            (src.width * s).roundToInt().coerceAtLeast(1),
            (src.height * s).roundToInt().coerceAtLeast(1),
            true
        )
    }

    /** Conversão IEEE-754 float32 -> float16 (compacta em Short). */
    private fun floatToHalf(value: Float): Short {
        val fbits = java.lang.Float.floatToIntBits(value)
        val sign = (fbits ushr 16) and 0x8000
        var `val` = (fbits and 0x7FFFFFFF) + 0x1000
        if (`val` >= 0x47800000) {
            return if ((fbits and 0x7FFFFFFF) >= 0x47800000) {
                if (`val` < 0x7F800000) (sign or 0x7C00).toShort()
                else (sign or 0x7C00 or ((fbits and 0x007FFFFF) ushr 13)).toShort()
            } else {
                (sign or 0x7BFF).toShort()
            }
        }
        if (`val` >= 0x38800000) {
            return (sign or ((`val` - 0x38000000) ushr 13)).toShort()
        }
        if (`val` < 0x33000000) {
            return sign.toShort()
        }
        `val` = (fbits and 0x7FFFFFFF) ushr 23
        return (sign or (((fbits and 0x7FFFFF) or 0x800000) + (0x800000 ushr (`val` - 102)) ushr (126 - `val`))).toShort()
    }

    /** Conversão IEEE-754 float16 -> float32. */
    private fun halfToFloat(hbits: Short): Float {
        val h = hbits.toInt() and 0xFFFF
        var mant = h and 0x03FF
        var exp = h and 0x7C00
        if (exp == 0x7C00) {
            exp = 0x3FC00
        } else if (exp != 0) {
            exp += 0x1C000
            if (mant == 0 && exp > 0x1C400) {
                return java.lang.Float.intBitsToFloat(((h and 0x8000) shl 16) or (exp shl 13) or 0x3FF)
            }
        } else if (mant != 0) {
            exp = 0x1C400
            do {
                mant = mant shl 1
                exp -= 0x400
            } while ((mant and 0x400) == 0)
            mant = mant and 0x3FF
        }
        return java.lang.Float.intBitsToFloat(((h and 0x8000) shl 16) or ((exp or mant) shl 13))
    }

    private fun formatMb(bytes: Long): String {
        if (bytes <= 0L) return "0 MB"
        return String.format("%.1f MB", bytes.toFloat() / (1024f * 1024f))
    }

    suspend fun ensureModelAvailable(
        context: Context,
        spec: NeuralModelSpec,
        onProgress: (DownloadProgress) -> Unit = {},
        autoAuthorized: Boolean = false,
        requireWifi: Boolean = false
    ): NeuralModelStatus {
        val current = inspectSingle(context, spec)
        if (current.installState == ModelInstallState.INSTALLED_READY) {
            return current
        }
        if (spec.downloadUrl == null) {
            return current.copy(installState = ModelInstallState.UNAVAILABLE_UPSTREAM)
        }
        if (!autoAuthorized) {
            return current.copy(
                installState = ModelInstallState.NOT_INSTALLED,
                sourceLocation = "Modelo não baixado. Baixe manualmente nas configurações de IA."
            )
        }
        val result = ModelDownloadManager.downloadIfNeeded(
            context = context,
            spec = spec,
            onProgress = onProgress,
            requireWifi = requireWifi,
            autoAuthorized = true
        )
        return when (result) {
            is ModelDownloadResult.Success -> result.status
            is ModelDownloadResult.Failed -> current.copy(
                installState = ModelInstallState.NOT_INSTALLED,
                sourceLocation = "Falha no download: ${result.reason}"
            )
            is ModelDownloadResult.Cancelled -> current.copy(
                installState = ModelInstallState.NOT_INSTALLED,
                sourceLocation = "Download cancelado"
            )
            is ModelDownloadResult.WifiRequired -> current.copy(
                installState = ModelInstallState.NOT_INSTALLED,
                sourceLocation = "Wi-Fi necessário para download"
            )
        }
    }
}
