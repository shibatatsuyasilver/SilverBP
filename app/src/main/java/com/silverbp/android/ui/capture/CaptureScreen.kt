package com.silverbp.android.ui.capture

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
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
import androidx.compose.material.icons.filled.Favorite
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
import androidx.lifecycle.withResumed
import com.silverbp.android.R
import com.silverbp.android.capture.CaptureSessionHolder
import com.silverbp.android.core.measurement.BpSessionStep
import com.silverbp.android.ui.confirm.BpReadingDraft
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

@Composable
fun CaptureScreen(
    onCaptured: (String) -> Unit,
    onManualEntry: () -> Unit,
    onClose: () -> Unit,
    vm: CaptureFlowViewModel = viewModel(),
    sessionStep: BpSessionStep? = null,
    workout: Boolean = false,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val phase by vm.phase.collectAsStateWithLifecycle()
    val readiness by vm.readiness.collectAsStateWithLifecycle()
    PhotoConsentDialog(vm.photoConsent)
    val openDraft: () -> Unit = if (sessionStep == null && !workout) {
        { onCaptured("draft") }
    } else vm::sessionDraftReady
    if (phase is CapturePhase.SessionDraftReady) {
        LaunchedEffect(vm, lifecycleOwner) {
            lifecycleOwner.lifecycle.withResumed {
                if (vm.consumeSessionDraft()) onCaptured("draft")
            }
        }
    }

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
    ) { uri ->
        if (uri != null) {
            vm.loadFromUri(uri, sessionStep, openDraft)
        }
    }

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
            val capture = ImageCapture.Builder().build()
            try {
                provider.unbindAll()
                provider.bindToLifecycle(
                    lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture
                )
                imageCapture = capture
            } catch (e: Exception) {
                Log.e("CaptureScreen", "[CaptureView] bind failed")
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
            aspectRatio = 1.0f,
            hasPermission = hasPermission,
            readiness = readiness,
            analyzing = if (phase is CapturePhase.Recognizing) stringResource(R.string.recognizing) else null,
            error = (phase as? CapturePhase.Error)?.message,
            guidance = when {
                workout -> stringResource(R.string.bpworkout_owner_capture, stringResource(R.string.bp_quality_rest))
                sessionStep != null ->
                    stringResource(R.string.bp_session_confirm_progress, sessionStep.sequence, sessionStep.targetCount) +
                        "\n" + stringResource(R.string.bp_quality_rest)
                else -> stringResource(R.string.bp_quality_rest)
            },
            icon = Icons.Filled.Favorite,
            onClose = onClose,
            onPickPhoto = {
                pickPhoto.launch(
                    androidx.activity.result.PickVisualMediaRequest(
                        ActivityResultContracts.PickVisualMedia.ImageOnly
                    )
                )
            },
            onManualEntry = onManualEntry,
            onRequestPermission = { permLauncher.launch(Manifest.permission.CAMERA) },
            onRetry = { vm.setCapturing() },
            onManualAfterError = openDraft,
            onShutter = shutter@ {
                val capture = imageCapture ?: return@shutter
                capturePhoto(context, capture) { bmp ->
                    if (bmp != null) {
                        vm.processCapturedImage(bmp, sessionStep, openDraft)
                    } else {
                        CaptureSessionHolder.put(
                            BpReadingDraft().forSession(sessionStep),
                        )
                        openDraft()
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
    // Decode stays on this per-shot executor; the result callback is posted to
    // the main thread because callers navigate (NavController is main-only).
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
                val bmp = com.silverbp.android.recognition.decodeFileWithExif(outFile)
                outFile.delete()
                finish(bmp)
            }
            override fun onError(exception: ImageCaptureException) {
                Log.e("CaptureScreen", "[CaptureView] capture failed")
                finish(null)
            }
        }
    )
}
