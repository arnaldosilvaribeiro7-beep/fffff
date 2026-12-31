package com.luminacam.app.ai

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.StatFs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

data class DownloadProgress(
    val specId: String,
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val fraction: Float,
    val statusText: String = "Baixando..."
)

sealed class ModelDownloadResult {
    data class Success(val status: NeuralModelStatus) : ModelDownloadResult()
    data class Cancelled(val spec: NeuralModelSpec) : ModelDownloadResult()
    data class Failed(val spec: NeuralModelSpec, val reason: String) : ModelDownloadResult()
    data class WifiRequired(val spec: NeuralModelSpec) : ModelDownloadResult()
}

/**
 * Gerenciador real de downloads HTTPS do modelo Real-ESRGAN-x4plus (ONNX).
 * - Suporta redirecionamentos HTTPS entre hosts (ex.: HuggingFace -> CDN LFS/Xet).
 * - Arquivo temporário (.part) com suporte a retomada (HTTP Range) e limpeza em HTTP 416/erro.
 * - Verifica tamanho mínimo real, SHA-256 e abertura efetiva no ONNX Runtime antes de ativar.
 * - Permite download manual explícito mesmo quando "download automático" está desativado.
 */
object ModelDownloadManager {

    private const val MIN_EXTRA_SPACE_BYTES = 32L * 1024L * 1024L
    private const val CONNECT_TIMEOUT_MS = 20_000
    private const val READ_TIMEOUT_MS = 45_000
    private const val MAX_RETRY_ATTEMPTS = 3
    private const val MAX_REDIRECTS = 6

    private val cancelFlags = ConcurrentHashMap<String, AtomicBoolean>()

    fun cancel(spec: NeuralModelSpec) {
        cancelFlags[spec.id]?.set(true)
    }

    fun deleteInstalled(context: Context, spec: NeuralModelSpec): Boolean {
        val f = NeuralModelManager.modelFile(context, spec)
        val tmp = tempFile(context, spec)
        var ok = true
        if (tmp.exists()) tmp.delete()
        if (f.exists()) ok = f.delete()
        NeuralModelManager.clearModelMeta(context, spec)
        return ok
    }

    fun availableStorageBytes(context: Context): Long {
        return runCatching {
            val stat = StatFs(NeuralModelManager.modelsDir(context).absolutePath)
            stat.availableBytes
        }.getOrDefault(0L)
    }

    fun isWifiConnected(context: Context): Boolean {
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = cm.activeNetwork ?: return@runCatching false
            val caps = cm.getNetworkCapabilities(network) ?: return@runCatching false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        }.getOrDefault(false)
    }

    fun hasAnyNetwork(context: Context): Boolean {
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = cm.activeNetwork ?: return@runCatching false
            val caps = cm.getNetworkCapabilities(network) ?: return@runCatching false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        }.getOrDefault(false)
    }

    /**
     * Download explícito (solicitado manualmente pelo usuário ou autorizado automaticamente).
     */
    suspend fun downloadModel(
        context: Context,
        spec: NeuralModelSpec,
        onProgress: (DownloadProgress) -> Unit,
        requireWifi: Boolean = false
    ): ModelDownloadResult = withContext(Dispatchers.IO) {
        if (!hasAnyNetwork(context)) {
            return@withContext ModelDownloadResult.Failed(spec, "Sem conexão com a internet.")
        }
        if (requireWifi && !isWifiConnected(context)) {
            return@withContext ModelDownloadResult.WifiRequired(spec)
        }

        var lastResult: ModelDownloadResult? = null
        for (attempt in 1..MAX_RETRY_ATTEMPTS) {
            if (attempt > 1) {
                onProgress(
                    DownloadProgress(
                        specId = spec.id,
                        bytesDownloaded = tempFile(context, spec).takeIf { it.exists() }?.length() ?: 0L,
                        totalBytes = spec.expectedBytes ?: -1L,
                        fraction = -1f,
                        statusText = "Tentativa $attempt de $MAX_RETRY_ATTEMPTS..."
                    )
                )
            }
            lastResult = attemptDownloadOnce(context, spec, onProgress)
            when (lastResult) {
                is ModelDownloadResult.Success,
                is ModelDownloadResult.Cancelled,
                is ModelDownloadResult.WifiRequired -> return@withContext lastResult
                is ModelDownloadResult.Failed -> {
                    if (attempt < MAX_RETRY_ATTEMPTS) {
                        delay(1500L * attempt)
                    }
                }
            }
        }
        lastResult ?: ModelDownloadResult.Failed(spec, "Falha desconhecida ao baixar modelo.")
    }

    private fun openConnectionFollowingRedirects(
        initialUrl: String,
        rangeStartBytes: Long
    ): Pair<HttpURLConnection, Int> {
        var currentUrl = initialUrl
        var redirects = 0
        while (redirects <= MAX_REDIRECTS) {
            if (!currentUrl.startsWith("https://")) {
                throw SecurityException("Redirecionamento inseguro bloqueado (apenas HTTPS).")
            }
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                requestMethod = "GET"
                setRequestProperty("User-Agent", "LuminaCam-Android/3.0")
                if (rangeStartBytes > 0L) {
                    setRequestProperty("Range", "bytes=$rangeStartBytes-")
                }
            }
            val code = conn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IllegalStateException("Redirecionamento HTTP $code sem destino.")
                }
                currentUrl = if (location.startsWith("http")) {
                    location
                } else {
                    URL(URL(currentUrl), location).toString()
                }
                redirects++
                continue
            }
            return conn to code
        }
        throw IllegalStateException("Muitos redirecionamentos ao baixar o modelo.")
    }

    private suspend fun attemptDownloadOnce(
        context: Context,
        spec: NeuralModelSpec,
        onProgress: (DownloadProgress) -> Unit
    ): ModelDownloadResult = withContext(Dispatchers.IO) {
        val urlStr = spec.downloadUrl
            ?: return@withContext ModelDownloadResult.Failed(
                spec,
                spec.availabilityNote.ifBlank { "Sem URL oficial verificada para download direto." }
            )

        val required = (spec.expectedBytes ?: (40L * 1024L * 1024L)) + MIN_EXTRA_SPACE_BYTES
        val freeBytes = availableStorageBytes(context)
        if (freeBytes in 1L until required) {
            return@withContext ModelDownloadResult.Failed(
                spec,
                "Espaço insuficiente no dispositivo (mín. ~72 MB livres)."
            )
        }

        val flag = AtomicBoolean(false)
        cancelFlags[spec.id] = flag
        val tmp = tempFile(context, spec)
        val target = NeuralModelManager.modelFile(context, spec)

        var conn: HttpURLConnection? = null
        try {
            var existingLen = if (tmp.exists()) tmp.length() else 0L
            var (opened, code) = openConnectionFollowingRedirects(urlStr, existingLen)
            conn = opened

            // HTTP 416 (Range Not Satisfiable): limpa temporário e recomeça do zero
            if (code == 416 && existingLen > 0L) {
                conn.disconnect()
                tmp.delete()
                existingLen = 0L
                val retry = openConnectionFollowingRedirects(urlStr, 0L)
                conn = retry.first
                code = retry.second
            }

            val resume = (code == HttpURLConnection.HTTP_PARTIAL && existingLen > 0L)
            if (code != HttpURLConnection.HTTP_OK && !resume) {
                tmp.delete()
                return@withContext ModelDownloadResult.Failed(spec, "Servidor retornou HTTP $code.")
            }

            // Bloqueia resposta HTML (ex.: página de erro / login retornada com HTTP 200)
            val contentType = conn.contentType?.lowercase().orEmpty()
            if (contentType.contains("text/html")) {
                tmp.delete()
                return@withContext ModelDownloadResult.Failed(
                    spec,
                    "O servidor retornou uma página HTML em vez do arquivo ONNX."
                )
            }

            val contentLen = conn.contentLengthLong
            val totalBytes = when {
                resume && contentLen > 0L -> existingLen + contentLen
                contentLen > 0L -> contentLen
                spec.expectedBytes != null -> spec.expectedBytes
                else -> -1L
            }

            var downloaded = if (resume) existingLen else 0L
            var lastEmit = 0L
            conn.inputStream.use { input ->
                FileOutputStream(tmp, resume).use { output ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        if (flag.get()) {
                            return@withContext ModelDownloadResult.Cancelled(spec)
                        }
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastEmit >= 120L || (totalBytes > 0L && downloaded >= totalBytes)) {
                            lastEmit = now
                            val frac = if (totalBytes > 0L) {
                                (downloaded.toFloat() / totalBytes).coerceIn(0f, 1f)
                            } else {
                                -1f
                            }
                            onProgress(
                                DownloadProgress(
                                    specId = spec.id,
                                    bytesDownloaded = downloaded,
                                    totalBytes = totalBytes,
                                    fraction = frac,
                                    statusText = if (resume) "Retomando download..." else "Baixando modelo..."
                                )
                            )
                        }
                    }
                    output.fd.sync()
                }
            }

            if (flag.get()) {
                return@withContext ModelDownloadResult.Cancelled(spec)
            }

            if (!tmp.exists() || tmp.length() < spec.minValidBytes) {
                val gotMb = String.format("%.1f MB", (tmp.length().toFloat() / (1024f * 1024f)))
                tmp.delete()
                return@withContext ModelDownloadResult.Failed(
                    spec,
                    "Arquivo baixado incompleto ($gotMb). Verifique a conexão e tente novamente."
                )
            }

            onProgress(
                DownloadProgress(
                    specId = spec.id,
                    bytesDownloaded = downloaded,
                    totalBytes = if (totalBytes > 0L) totalBytes else downloaded,
                    fraction = 1f,
                    statusText = "Verificando integridade e ONNX Runtime..."
                )
            )

            if (spec.expectedSha256 != null) {
                val actualHash = NeuralModelManager.computeSha256(tmp)
                if (!actualHash.equals(spec.expectedSha256, ignoreCase = true)) {
                    tmp.delete()
                    return@withContext ModelDownloadResult.Failed(spec, "Falha na verificação SHA-256.")
                }
            }

            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }

            val verified = NeuralModelManager.verifyModelIntegrity(context, spec)
            if (verified.installState != ModelInstallState.INSTALLED_READY) {
                target.delete()
                NeuralModelManager.clearModelMeta(context, spec)
                return@withContext ModelDownloadResult.Failed(spec, verified.sourceLocation)
            }

            ModelDownloadResult.Success(verified)
        } catch (_: CancellationException) {
            ModelDownloadResult.Cancelled(spec)
        } catch (t: Throwable) {
            ModelDownloadResult.Failed(spec, t.message ?: "Erro de rede ao baixar modelo.")
        } finally {
            cancelFlags.remove(spec.id)
            runCatching { conn?.disconnect() }
        }
    }

    /**
     * Download sob demanda: retorna sucesso se já instalado e válido; caso contrário exige
     * autorização automática OU uso explícito de [downloadModel] por ação direta do usuário.
     */
    suspend fun downloadIfNeeded(
        context: Context,
        spec: NeuralModelSpec,
        onProgress: (DownloadProgress) -> Unit,
        requireWifi: Boolean = false,
        autoAuthorized: Boolean = false
    ): ModelDownloadResult = withContext(Dispatchers.IO) {
        val current = NeuralModelManager.inspectSingle(context, spec)
        if (current.installState == ModelInstallState.INSTALLED_READY) {
            return@withContext ModelDownloadResult.Success(current)
        }
        if (!autoAuthorized) {
            return@withContext ModelDownloadResult.Failed(
                spec,
                "Download automático desativado. Use o botão Baixar nas configurações de IA."
            )
        }
        downloadModel(context, spec, onProgress, requireWifi = requireWifi)
    }

    private fun tempFile(context: Context, spec: NeuralModelSpec): File {
        return File(NeuralModelManager.modelsDir(context), "${spec.fileName}.part")
    }
}
