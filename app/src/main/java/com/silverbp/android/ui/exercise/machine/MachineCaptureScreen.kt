package com.silverbp.android.ui.exercise.machine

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
import androidx.compose.material.icons.filled.FitnessCenter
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
import com.silverbp.android.ui.capture.CameraControls
import com.silverbp.android.ui.capture.PhotoConsentDialog
import com.silverbp.android.ui.capture.photoRestriction
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Live in-app camera capture for a gym-machine console — mirrors the BP
 * [com.silverbp.android.ui.capture.CaptureScreen]: a full-screen CameraX
 * preview with a wide framing guide and a shutter button, so the user aims at
 * the console and shoots directly (and the OCR gets a full-resolution photo).
 * The captured bitmap is fed to [MachineCaptureViewModel.analyzeBitmap]; on
 * success/failure [onAnalyzed] navigates to [MachineConfirmScreen].
 */
@Composable
fun MachineCaptureScreen(
    onAnalyzed: () -> Unit,
    onBack: () -> Unit,
    vm: MachineCaptureViewModel = viewModel(),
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
                Log.e("MachineCapture", "[Capture] bind failed")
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
            aspectRatio = 1.7f,
            hasPermission = hasPermission,
            readiness = readiness,
            analyzing = if (capture is MachineCapturePhase.Analyzing) stringResource(R.string.machine_analyzing) else null,
            error = (capture as? MachineCapturePhase.Error)?.message,
            guidance = stringResource(R.string.machine_capture_hint),
            icon = Icons.Filled.FitnessCenter,
            shutterLabel = stringResource(R.string.machine_capture_title),
            galleryLabel = stringResource(R.string.pick_from_library),
            manualLabel = stringResource(R.string.machine_manual_entry),
            onClose = { vm.discardPendingDraft(); onBack() },
            onPickPhoto = {
                pickPhoto.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                )
            },
            // When recognition is disabled there is no failed capture to unlock the manual form.
            onManualEntry = if (readiness.photoRestriction != null) {
                { vm.discardPendingDraft(); onAnalyzed() }
            } else null,
            onRequestPermission = { permLauncher.launch(Manifest.permission.CAMERA) },
            onRetry = { vm.discardPendingDraft(); vm.resetCapture() },
            onManualAfterError = { vm.resetCapture(); onAnalyzed() },
            onShutter = shutter@ {
                val cap = imageCapture ?: return@shutter
                capturePhoto(context, cap) { bmp ->
                    if (bmp != null) {
                        vm.analyzeBitmap(bmp, onAnalyzed)
                    } else {
                        // Open the blank manual form if no draft was staged.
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
                    Log.e("MachineCapture", "[Capture] decode failed")
                    null
                } finally {
                    outFile.delete()
                }
                finish(bmp)
            }
            override fun onError(exception: ImageCaptureException) {
                Log.e("MachineCapture", "[Capture] capture failed")
                finish(null)
            }
        }
    )
}
