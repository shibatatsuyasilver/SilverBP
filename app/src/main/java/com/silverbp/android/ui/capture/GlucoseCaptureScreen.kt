package com.silverbp.android.ui.capture

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.recognition.decodeFileWithExif
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Live in-app camera capture for a blood-glucose meter LCD — the glucose analogue
 * of [com.silverbp.android.ui.exercise.machine.MachineCaptureScreen]: a full-screen
 * CameraX preview with a corner framing guide and a shutter button. The captured
 * bitmap is fed to [GlucoseCaptureViewModel.analyzeBitmap]; on success/failure
 * [onAnalyzed] navigates to ConfirmGlucoseScreen.
 *
 * Graceful degradation is first-class here: the emulator cannot run LiteRT Gemma,
 * so when the model is not loaded (or analysis fails) the screen still stages a
 * blank manual draft and offers "enter manually" — manual entry is the primary,
 * always-available path.
 */
@Composable
fun GlucoseCaptureScreen(
    onAnalyzed: () -> Unit,
    onBack: () -> Unit,
    vm: GlucoseCaptureViewModel = viewModel(),
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val capture by vm.capturePhase.collectAsStateWithLifecycle()
    val readiness by vm.readiness.collectAsStateWithLifecycle()
    PhotoConsentDialog(vm.photoConsent)

    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> hasPermission = granted }

    LaunchedEffect(Unit) {
        if (!hasPermission) permLauncher.launch(Manifest.permission.CAMERA)
    }

    val pickPhoto = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri -> if (uri != null) vm.analyzeUri(uri, onAnalyzed) }

    val previewView = remember { PreviewView(context) }
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    val cameraProviderState = remember { mutableStateOf<ProcessCameraProvider?>(null) }

    if (hasPermission) {
        LaunchedEffect(previewView) {
            val provider = ProcessCameraProvider.getInstance(context).get()
            cameraProviderState.value = provider
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            val cap = ImageCapture.Builder().build()
            try {
                provider.unbindAll()
                provider.bindToLifecycle(
                    lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, cap
                )
                imageCapture = cap
            } catch (e: Exception) {
                Log.e("GlucoseCapture", "[Capture] bind failed")
            }
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            cameraProviderState.value?.unbindAll()
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        if (hasPermission) {
            AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
        }
        CameraControls(
            aspectRatio = 1.4f,
            hasPermission = hasPermission,
            readiness = readiness,
            analyzing = if (capture is GlucoseCapturePhase.Analyzing) stringResource(R.string.glucose_analyzing) else null,
            error = (capture as? GlucoseCapturePhase.Error)?.message,
            guidance = stringResource(R.string.glucose_capture_hint),
            icon = Icons.Filled.WaterDrop,
            manualLabel = stringResource(R.string.glucose_manual_entry),
            onClose = { vm.discardPendingDraft(); onBack() },
            onPickPhoto = {
                pickPhoto.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                )
            },
            onManualEntry = { vm.discardPendingDraft(); onAnalyzed() },
            onRequestPermission = { permLauncher.launch(Manifest.permission.CAMERA) },
            onRetry = { vm.discardPendingDraft(); vm.resetCapture() },
            onManualAfterError = { vm.resetCapture(); onAnalyzed() },
            onShutter = shutter@ {
                val cap = imageCapture ?: return@shutter
                capturePhoto(context, cap) { bmp ->
                    if (bmp != null) {
                        vm.analyzeBitmap(bmp, onAnalyzed)
                    } else {
                        // Shutter failed before any draft staged — drop any
                        // stale draft so the confirm form opens blank.
                        vm.discardPendingDraft()
                        onAnalyzed()
                    }
                }
            },
        )
    }
}

private fun capturePhoto(
    context: Context,
    capture: ImageCapture,
    onResult: (Bitmap?) -> Unit,
) {
    val cacheDir = File(context.cacheDir, "capture").apply { mkdirs() }
    val outFile = File(cacheDir, "${UUID.randomUUID()}.jpg")
    val output = ImageCapture.OutputFileOptions.Builder(outFile).build()
    // Decode on a per-shot worker; deliver the final callback on main for navigation.
    val executor = Executors.newSingleThreadExecutor()
    val mainExecutor = ContextCompat.getMainExecutor(context)
    fun finish(bmp: Bitmap?) {
        executor.shutdown()
        mainExecutor.execute { onResult(bmp) }
    }
    capture.takePicture(
        output,
        executor,
        object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                val bmp = try {
                    decodeFileWithExif(outFile)
                } catch (t: Throwable) {
                    Log.e("GlucoseCapture", "[Capture] decode failed")
                    null
                } finally {
                    outFile.delete()
                }
                finish(bmp)
            }
            override fun onError(exception: ImageCaptureException) {
                Log.e("GlucoseCapture", "[Capture] capture failed")
                finish(null)
            }
        }
    )
}
