package com.polydock.app.ui

import android.Manifest
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation

/** [onText] returns false for a code that is not a PolyDock pairing code. */
@Composable
fun QrScannerScreen(onText: (String) -> Boolean, onBack: () -> Unit) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(Permissions.cameraGranted(context)) }
    var wrongCode by remember { mutableStateOf(false) }
    var cameraFailed by remember { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) {
        if (!granted) request.launch(Manifest.permission.CAMERA)
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("Back") }
            Text("Scan QR code", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 8.dp))
        }
        when {
            !granted -> {
                Text("The camera is needed to scan the code. You can also go back and pair with a PIN.")
                Button(onClick = { request.launch(Manifest.permission.CAMERA) }) { Text("Allow camera") }
                TextButton(onClick = { context.startActivity(Permissions.appSettings(context)) }) {
                    Text("App settings")
                }
            }

            cameraFailed -> Text("The camera could not be started. Go back and pair with a PIN.")

            else -> {
                Text(
                    if (wrongCode) "That isn't a PolyDock pairing code." else "Point at the code on the PC's Pairing tab.",
                )
                CameraScanner(
                    onText = { wrongCode = !onText(it) },
                    onFailure = { cameraFailed = true },
                    modifier = Modifier.fillMaxWidth().weight(1f),
                )
            }
        }
    }
}

@Composable
private fun CameraScanner(onText: (String) -> Unit, onFailure: () -> Unit, modifier: Modifier) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val view = remember { PreviewView(context) }
    val currentOnText by rememberUpdatedState(onText)

    LaunchedEffect(owner) {
        val analysisThread = Executors.newSingleThreadExecutor()
        try {
            val provider = ProcessCameraProvider.awaitInstance(context)
            val preview = Preview.Builder().build()
            preview.setSurfaceProvider(view.surfaceProvider)
            // The default 640x480 is marginal for a QR code on a monitor.
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setResolutionStrategy(
                            ResolutionStrategy(
                                Size(1280, 720),
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                            ),
                        )
                        .build(),
                )
                .build()
            val main = context.mainExecutor
            analysis.setAnalyzer(analysisThread, QrAnalyzer { text -> main.execute { currentOnText(text) } })
            provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            try {
                awaitCancellation()
            } finally {
                provider.unbind(preview, analysis)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            onFailure()
        } finally {
            analysisThread.shutdown()
        }
    }

    AndroidView(factory = { view }, modifier = modifier)
}

private class QrAnalyzer(private val onText: (String) -> Unit) : ImageAnalysis.Analyzer {
    private val reader = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true,
            ),
        )
    }
    private var luminance = ByteArray(0)
    private var last: String? = null

    override fun analyze(image: ImageProxy) {
        try {
            val width = image.width
            val height = image.height
            if (luminance.size != width * height) luminance = ByteArray(width * height)
            // The Y plane is the grey image; its rows may be padded.
            val plane = image.planes[0]
            val buffer = plane.buffer
            for (row in 0 until height) {
                buffer.position(row * plane.rowStride)
                buffer.get(luminance, row * width, width)
            }
            val source = PlanarYUVLuminanceSource(luminance, width, height, 0, 0, width, height, false)
            val text = reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
            if (text != last) {
                last = text
                onText(text)
            }
        } catch (_: ReaderException) {
            // No readable code in this frame.
        } finally {
            reader.reset()
            image.close()
        }
    }
}
