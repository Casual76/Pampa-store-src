package com.pampa.store.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.pampa.store.R
import dev.antigravity.fluidengine.security.LocalFluidAppLock
import dev.antigravity.fluidengine.security.rememberFluidLockSafeLauncher
import dev.antigravity.fluidengine.security.startExternal
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.fluid.FluidTextField
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal object QrImageDecoder {
    /** Luminanza contigua, dopo aver applicato crop e stride del piano Y. */
    fun decode(y: ByteArray, width: Int, height: Int, rotation: Int = 0): String? {
        if (width <= 0 || height <= 0 || width.toLong() * height != y.size.toLong()) return null
        val rotated = when (rotation) {
            0 -> y
            90, 180, 270 -> ByteArray(y.size).also { pixels ->
                for (row in 0 until height) {
                    for (column in 0 until width) {
                        val target = when (rotation) {
                            90 -> column * height + height - 1 - row
                            180 -> y.lastIndex - (row * width + column)
                            else -> (width - 1 - column) * height + row
                        }
                        pixels[target] = y[row * width + column]
                    }
                }
            }
            else -> return null
        }
        val sideways = rotation == 90 || rotation == 270
        val w = if (sideways) height else width
        val h = if (sideways) width else height
        return try {
            val crop = PlanarYUVLuminanceSource(rotated, w, h, 0, 0, w, h, false)
            QRCodeReader().decode(BinaryBitmap(HybridBinarizer(crop))).text
        } catch (_: Exception) {
            null
        }
    }

    fun decode(image: ImageProxy): String? {
        val plane = image.planes.firstOrNull() ?: return null
        val crop = image.cropRect
        if (crop.left < 0 || crop.top < 0 || crop.right > image.width || crop.bottom > image.height ||
            crop.width() <= 0 || crop.height() <= 0 || plane.rowStride <= 0 || plane.pixelStride <= 0
        ) return null
        val buffer = plane.buffer.duplicate()
        val base = buffer.position()
        val last = base + (crop.bottom - 1L) * plane.rowStride + (crop.right - 1L) * plane.pixelStride
        if (last >= buffer.limit()) return null
        val y = ByteArray(crop.width() * crop.height())
        for (row in 0 until crop.height()) {
            val offset = base + (crop.top + row) * plane.rowStride + crop.left * plane.pixelStride
            if (plane.pixelStride == 1) {
                buffer.position(offset)
                buffer.get(y, row * crop.width(), crop.width())
            } else {
                for (column in 0 until crop.width()) {
                    y[row * crop.width() + column] = buffer.get(offset + column * plane.pixelStride)
                }
            }
        }
        return decode(y, crop.width(), crop.height(), image.imageInfo.rotationDegrees)
    }
}

@Composable
internal fun QrScannerScreen(
    onBack: () -> Unit,
    onCode: (String) -> Unit,
    enabled: Boolean = true,
    message: HubNote? = null,
) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val appLock = LocalFluidAppLock.current
    val hasCamera = context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var denied by rememberSaveable { mutableStateOf(false) }
    var cameraError by remember { mutableStateOf(false) }
    var manual by remember { mutableStateOf("") }
    val permission = rememberFluidLockSafeLauncher(ActivityResultContracts.RequestPermission()) {
        granted = it
        denied = !it
    }

    HubScreen(R.string.hub_scan_qr, onBack, message = message) {
        item {
            when {
                !hasCamera || cameraError -> Text(stringResource(R.string.hub_camera_unavailable))
                granted -> CameraQrPreview(enabled, onCode, onFailure = { cameraError = true })
                else -> FluidListGroup(glass = true) {
                    FluidListRow(
                        title = stringResource(R.string.hub_allow_camera),
                        subtitle = stringResource(if (denied) R.string.hub_camera_denied else R.string.hub_camera_explainer),
                        onClick = { permission.launch(Manifest.permission.CAMERA) },
                    )
                    if (denied) {
                        FluidListDivider()
                        FluidListRow(
                            title = stringResource(R.string.hub_open_settings),
                            subtitle = "",
                            onClick = {
                                val settingsIntent = Intent(
                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.fromParts("package", context.packageName, null),
                                )
                                runCatching { appLock.startExternal(context, settingsIntent) }
                            },
                        )
                    }
                }
            }
        }
        item {
            val pasteLabel = stringResource(R.string.hub_paste_qr)
            FluidTextField(
                value = manual,
                onValueChange = { manual = it.take(4096) },
                label = pasteLabel,
                placeholder = pasteLabel,
                secret = true,
                glass = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        item {
            FluidListGroup(glass = true) {
                FluidListRow(
                    title = stringResource(R.string.hub_confirm),
                    subtitle = "",
                    onClick = if (enabled && manual.isNotBlank()) {
                        {
                            val code = manual.trim()
                            manual = ""
                            onCode(code)
                        }
                    } else null,
                )
            }
        }
    }
}

@Composable
private fun CameraQrPreview(
    enabled: Boolean,
    onCode: (String) -> Unit,
    onFailure: () -> Unit,
) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val view = remember(context) { PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }
    val currentEnabled by rememberUpdatedState(enabled)
    val currentOnCode by rememberUpdatedState(onCode)
    val currentOnFailure by rememberUpdatedState(onFailure)
    val lastDelivered = remember { AtomicReference<String?>(null) }

    AndroidView(factory = { view }, modifier = Modifier.fillMaxWidth().height(270.dp))
    DisposableEffect(view, owner) {
        val executor = Executors.newSingleThreadExecutor()
        val main = ContextCompat.getMainExecutor(context)
        val future = ProcessCameraProvider.getInstance(context)
        val preview = Preview.Builder().build()
        val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
        val active = AtomicBoolean(true)
        val delivering = AtomicBoolean(false)
        var nextScanAt = 0L
        var provider: ProcessCameraProvider? = null

        analysis.setAnalyzer(executor) { image ->
            try {
                val now = SystemClock.elapsedRealtime()
                if (active.get() && currentEnabled && !delivering.get() && now >= nextScanAt) {
                    nextScanAt = now + 120
                    val text = QrImageDecoder.decode(image)
                    if (text != null && text != lastDelivered.get() && delivering.compareAndSet(false, true)) {
                        lastDelivered.set(text)
                        main.execute {
                            try {
                                if (active.get() && currentEnabled) currentOnCode(text)
                            } finally {
                                delivering.set(false)
                            }
                        }
                    }
                }
            } finally {
                image.close()
            }
        }
        future.addListener({
            if (active.get()) {
                try {
                    provider = future.get()
                    val camera = if (provider?.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) == true) {
                        CameraSelector.DEFAULT_BACK_CAMERA
                    } else CameraSelector.DEFAULT_FRONT_CAMERA
                    preview.setSurfaceProvider(view.surfaceProvider)
                    provider?.bindToLifecycle(owner, camera, preview, analysis)
                } catch (_: Exception) {
                    currentOnFailure()
                }
            }
        }, main)

        onDispose {
            active.set(false)
            analysis.clearAnalyzer()
            provider?.unbind(preview, analysis)
            executor.shutdown()
        }
    }
}
