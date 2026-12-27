package com.silverbp.android.recognition

import android.content.Context
import com.silverbp.android.di.ServiceLocator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Background lifecycle for the user-selected local model variant.
 *
 * - [start] (called from `SilverBpApplication.onCreate`) checks whether the
 *   currently-selected variant is already on disk and preloads it. No-op for
 *   the cloud backend or when the file isn't present yet.
 * - [downloadAndPreload] (wired to Settings → "下載並載入模型") fetches the
 *   selected variant from its catalog URL and preloads on completion.
 * - [switchTo] (called when the user picks a different variant) tears down
 *   the running engine and preloads the new variant if its file is present.
 */
object ModelBootstrap {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun start(context: Context) {
        val downloader = ModelDownloader(context.applicationContext)
        scope.launch {
            val settings = ServiceLocator.userSettings.flow.first()
            when (settings.recognitionBackend) {
                RecognitionBackend.Cloud, RecognitionBackend.OpenAI,
                RecognitionBackend.Anthropic, RecognitionBackend.XAI -> Unit
                RecognitionBackend.AICore -> {
                    // AICore manages its own model bytes; warm it (and trigger
                    // download if needed) so the first capture isn't the slow path.
                    runCatching { AICoreBpService.preload(context.applicationContext) }
                        .onFailure { e ->
                            android.util.Log.w("ModelBootstrap", "[ModelLoad] AICore preload at start failed")
                        }
                }
                RecognitionBackend.Local -> {
                    val variant = ModelCatalog.byId(settings.selectedModelId)
                    // A present file might be truncated / corrupted / swapped; re-verify
                    // its bytes against the catalog-pinned sha256 before preload so a bad
                    // model is re-fetched instead of failing opaquely in the native engine.
                    // The `isDownloaded` short-circuit gates the hash so it only runs when
                    // a file is actually present.
                    if (downloader.isDownloaded(variant) && verifyChecksum(downloader, variant)) {
                        // Only sweep legacy orphans once the new file is in place,
                        // so a power-cut mid-rename can't strand the user.
                        cleanupLegacyModelFiles(context.applicationContext)
                        preload(context.applicationContext, variant)
                    } else if (downloader.hasPartialDownload(variant)) {
                        // An interrupted download left a `.part` file — resume it
                        // in the foreground worker (continues via the Range header).
                        // Honor the user's cellular opt-in so a resume isn't stuck
                        // waiting for Wi-Fi when they'd already allowed mobile data.
                        ModelDownloadWorker.enqueue(
                            context.applicationContext,
                            variant.id,
                            allowMetered = settings.allowDownloadOverCellular,
                        )
                    }
                }
            }
        }
    }

    /** Cloud availability is independent of the shared on-device loading phase. */
    fun onProviderSelected(backend: RecognitionBackend) {
        if (backend.isCloud) return
        val status = ServiceLocator.modelLoadStatus
        if (status.isBusy) return
        val gemma = backend == RecognitionBackend.Local
        val loaded = if (gemma) GemmaBpService.isLoaded() else AICoreBpService.isLoaded()
        status.set(if (loaded) ModelLoadPhase.Ready else ModelLoadPhase.Idle)
        // Warm a previously downloaded Gemma. Nano downloads still require the Settings action.
        if (gemma && !loaded) reloadCurrentVariant(ServiceLocator.context)
    }

    /**
     * Re-verify a present model file against its catalog-pinned sha256 before we
     * hand it to [preload]. A truncated / corrupted / swapped file otherwise loads
     * and fails opaquely deep in the native engine. On mismatch we delete the file
     * (and any `.part`) and return false so [start] treats the variant as
     * not-downloaded and the normal download path re-fetches it.
     *
     * Returns true when the file is trustworthy: either the hash matches, or the
     * variant pins no sha256 (skip — keeps the prior "exists & non-empty" gate, no
     * behavior change). Reuses [ModelDownloader.sha256]; the one-time, large-file
     * hashing runs on [Dispatchers.IO] so it never touches the main thread. Callers
     * must gate this behind [ModelDownloader.isDownloaded] (a file must be present).
     */
    private suspend fun verifyChecksum(downloader: ModelDownloader, variant: ModelVariant): Boolean {
        val expected = variant.sha256 ?: return true  // no pin → no behavior change
        val actual = withContext(Dispatchers.IO) {
            runCatching { downloader.sha256(downloader.targetFile(variant)) }.getOrNull()
        }
        if (actual != null && actual.equals(expected, ignoreCase = true)) return true
        val deleted = downloader.deleteVariant(variant)
        android.util.Log.w("ModelBootstrap", "[ModelLoad] checksum mismatch")
        return false
    }

    /**
     * Delete `.litertlm`/`.task` files in `filesDir/models/` that aren't claimed
     * by any current [ModelCatalog] variant — e.g. the pre-MTP
     * `gemma-4-E2B-it.litertlm` left over when the catalog moved to the
     * `-mtp` filename. Best-effort; logs but never throws.
     */
    private fun cleanupLegacyModelFiles(context: Context) {
        val dir = java.io.File(context.filesDir, "models")
        if (!dir.isDirectory) return
        val keep = ModelCatalog.variants.map { it.filename }.toSet()
        dir.listFiles()?.forEach { file ->
            if (!file.isFile) return@forEach
            val name = file.name
            if (name in keep) return@forEach
            // Don't touch in-flight `.part` downloads.
            if (name.endsWith(".part")) return@forEach
            // Only sweep things that look like our model files.
            if (!name.endsWith(".litertlm") && !name.endsWith(".task")) return@forEach
            val deleted = runCatching { file.delete() }.getOrDefault(false)
            android.util.Log.i("ModelBootstrap", "[ModelLoad] legacy file cleanup")
        }
    }

    /**
     * Settings-triggered "preload AICore (Gemini Nano)" — checks status,
     * downloads if needed, warms the engine. Mirrors [downloadAndPreload]
     * for the LiteRT-LM path. Errors surface through [ModelLoadStatus].
     */
    fun preloadAICore(context: Context) {
        val ctx = context.applicationContext
        scope.launch {
            // Tear down any running LiteRT-LM engine so we don't double-occupy GPU/RAM.
            GemmaBpService.tearDown()
            runCatching { AICoreBpService.preload(ctx) }
                .onFailure { e ->
                    android.util.Log.w("ModelBootstrap", "[ModelLoad] AICore preload failed")
                }
        }
    }

    /**
     * Kick off (or keep) the model download as a **foreground** WorkManager job
     * so it survives app-backgrounding / the screen leaving / the process being
     * reclaimed — and auto-resumes via the `.part` Range header after a kill.
     * Progress + final state still flow through [ServiceLocator.modelLoadStatus],
     * so callers and the UI are unchanged. See [ModelDownloadWorker].
     */
    fun downloadAndPreload(
        context: Context,
        variant: ModelVariant,
        hfToken: String? = null,
        sha256: String? = null,
        allowMetered: Boolean = false,
    ) {
        ServiceLocator.modelLoadStatus.set(ModelLoadPhase.Downloading(0f, variant.id))
        ModelDownloadWorker.enqueue(
            context.applicationContext, variant.id, hfToken, sha256, allowMetered,
        )
    }

    /**
     * Load the just-downloaded [variant] into the engine (Loading → Ready).
     * Public entry for [ModelDownloadWorker] to call on download completion;
     * thin wrapper over the shared [preload].
     */
    suspend fun preloadVariant(context: Context, variant: ModelVariant) =
        preload(context.applicationContext, variant)

    /**
     * Delete a downloaded variant to free space. If it's the currently-selected
     * (possibly loaded) variant, tear the engine down and reset to Idle so every
     * capture gate falls back to "not ready". selectedModelId is left pointing at
     * it — matches the existing "selected but not downloaded" state, so re-download
     * just works.
     */
    suspend fun deleteVariant(context: Context, variant: ModelVariant) {
        val ctx = context.applicationContext
        val downloader = ModelDownloader(ctx)
        val isCurrent = ServiceLocator.userSettings.flow.first().selectedModelId == variant.id
        if (isCurrent) {
            GemmaBpService.tearDown()
            ServiceLocator.modelLoadStatus.set(ModelLoadPhase.Idle)
        }
        val deleted = downloader.deleteVariant(variant)
        // Keep the persisted flag honest (used only for backup, not gating).
        ServiceLocator.userSettings.setModelDownloaded(
            ModelCatalog.variants.any { downloader.isDownloaded(it) },
        )
        android.util.Log.i("ModelBootstrap", "[ModelLoad] model deletion completed")
    }

    fun switchTo(context: Context, variant: ModelVariant) {
        val downloader = ModelDownloader(context.applicationContext)
        scope.launch {
            ServiceLocator.userSettings.setSelectedModelId(variant.id)
            GemmaBpService.tearDown()
            // #11: an already-downloaded file is preloaded here without a re-download,
            // so re-verify its bytes against the catalog-pinned sha256 first — same
            // gate as [start]. A truncated / corrupted / swapped file is deleted by
            // verifyChecksum and falls through to Idle (re-download path), instead of
            // failing opaquely in the native engine.
            if (downloader.isDownloaded(variant) && verifyChecksum(downloader, variant)) {
                preload(context.applicationContext, variant)
            } else {
                ServiceLocator.modelLoadStatus.set(ModelLoadPhase.Idle)
            }
        }
    }

    /**
     * Tear down the running engine and re-preload the currently-selected variant.
     * Used by Settings when the user changes a tunable (e.g. maxNumTokens) that
     * is only read at engine init time.
     */
    fun reloadCurrentVariant(context: Context) {
        val downloader = ModelDownloader(context.applicationContext)
        scope.launch {
            val variantId = ServiceLocator.userSettings.flow.first().selectedModelId
            val variant = ModelCatalog.byId(variantId)
            GemmaBpService.tearDown()
            if (downloader.isDownloaded(variant) && verifyChecksum(downloader, variant)) {
                preload(context.applicationContext, variant)
            } else {
                ServiceLocator.modelLoadStatus.set(ModelLoadPhase.Idle)
            }
        }
    }

    /**
     * Release the native LiteRT engine and its OpenCL GPU context. Called from
     * [MainActivity.onDestroy] when the user exits the app — without this, the
     * leaked GPU context can wedge the device's GPU driver until reboot.
     *
     * Runs the suspending [GemmaBpService.tearDown] under a timeout so a stuck
     * native cleanup can't block the UI thread indefinitely. Best-effort: if
     * the timeout fires, we let the OS reclaim the process.
     */
    fun shutdown() {
        runBlocking {
            withTimeoutOrNull(2_000) {
                GemmaBpService.tearDown()
                AICoreBpService.tearDown()
            }
        }
    }

    private suspend fun preload(context: Context, variant: ModelVariant) {
        val status = ServiceLocator.modelLoadStatus
        val downloader = ModelDownloader(context)
        val settings = ServiceLocator.userSettings.flow.first()
        val maxTokens = settings.maxNumTokens
        // Speculative decoding requires both a user-side opt-in and an MTP-capable
        // .litertlm. 3n (.task / MediaPipe) variants stay false regardless.
        val speculative = settings.enableSpeculativeDecoding && variant.supportsSpeculativeDecoding
        status.set(ModelLoadPhase.Loading)
        try {
            GemmaBpService.preload(context, downloader.targetFile(variant), maxTokens, speculative)
            status.set(ModelLoadPhase.Ready)
        } catch (e: Throwable) {
            status.set(ModelLoadPhase.Failed(e.message ?: "preload failed"))
        }
    }
}
