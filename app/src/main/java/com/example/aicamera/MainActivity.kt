package com.example.aicamera

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.provider.MediaStore
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.mlkit.vision.MlKitAnalyzer
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2

data class CapturedShot(
    val id: Long,
    val rawBitmap: Bitmap,
    val appliedFilter: String,
    val bokehApplied: Boolean
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                AICameraApp()
            }
        }
    }
}

@Composable
fun AICameraApp() {
    val context = LocalContext.current
    val permissions = arrayOf(
        Manifest.permission.CAMERA,
        Manifest.permission.RECORD_AUDIO
    )

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        hasCameraPermission = result[Manifest.permission.CAMERA] == true
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            launcher.launch(permissions)
        }
    }

    if (hasCameraPermission) {
        CameraScreen()
    } else {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "Camera permission is required to run AI Camera.",
                color = Color.White
            )
        }
    }
}

@Composable
fun CameraScreen() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // Core Camera & AI States
    var guidanceText by remember { mutableStateOf("Point camera at your subject") }
    var isAligned by remember { mutableStateOf(false) }
    var aiSuggestedFilter by remember { mutableStateOf("NATURAL") }
    var selectedEffectMode by remember { mutableStateOf("AUTO") }
    var subjectBox by remember { mutableStateOf<RectF?>(null) }

    // Pro Feature States
    var framingMode by remember { mutableStateOf("RIGHT 1/3") }
    var smileTriggerEnabled by remember { mutableStateOf(false) }
    var bokehEnabled by remember { mutableStateOf(false) }
    var voiceShutterEnabled by remember { mutableStateOf(false) }
    var autoShutterEnabled by remember { mutableStateOf(true) }
    var isFrontCamera by remember { mutableStateOf(false) }

    // Timers, Zoom, Exposure, Focus, Horizon
    var countdown by remember { mutableIntStateOf(0) }
    var flashEffect by remember { mutableStateOf(false) }
    var zoomRatio by remember { mutableFloatStateOf(1f) }
    var exposureIndex by remember { mutableIntStateOf(0) }
    var focusPoint by remember { mutableStateOf<Offset?>(null) }
    var rollDegrees by remember { mutableFloatStateOf(0f) }

    // In-App Multi-Photo Reel States
    val sessionShots = remember { mutableStateListOf<CapturedShot>() }
    var showReelViewer by remember { mutableStateOf(false) }
    var activeReelIndex by remember { mutableIntStateOf(0) }

    val effectiveFilter = if (selectedEffectMode == "AUTO") aiSuggestedFilter else selectedEffectMode

    val cameraController = remember {
        LifecycleCameraController(context).apply {
            bindToLifecycle(lifecycleOwner)
        }
    }

    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }

    // Horizon Level Sensor
    DisposableEffect(Unit) {
        val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val accel = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val x = event.values[0]
                val y = event.values[1]
                val angle = Math.toDegrees(atan2(x.toDouble(), y.toDouble())).toFloat()
                rollDegrees = angle
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        accel?.let {
            sensorManager.registerListener(listener, it, SensorManager.SENSOR_DELAY_UI)
        }
        onDispose {
            sensorManager.unregisterListener(listener)
        }
    }

    // Voice Shutter Listener ("cheese" or "snap")
    DisposableEffect(voiceShutterEnabled) {
        var speechRecognizer: SpeechRecognizer? = null
        if (voiceShutterEnabled &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED &&
            SpeechRecognizer.isRecognitionAvailable(context)
        ) {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(context)
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            }
            val listener = object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onError(error: Int) {
                    if (voiceShutterEnabled) {
                        try { speechRecognizer?.startListening(intent) } catch (_: Exception) {}
                    }
                }
                override fun onResults(results: Bundle?) {
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                    if (matches.any { it.contains("cheese", true) || it.contains("snap", true) }) {
                        flashEffect = true
                        captureShot(context, cameraController, effectiveFilter, bokehEnabled) { shot ->
                            sessionShots.add(0, shot)
                            activeReelIndex = 0
                        }
                    }
                    if (voiceShutterEnabled) {
                        try { speechRecognizer?.startListening(intent) } catch (_: Exception) {}
                    }
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                    if (matches.any { it.contains("cheese", true) || it.contains("snap", true) }) {
                        flashEffect = true
                        captureShot(context, cameraController, effectiveFilter, bokehEnabled) { shot ->
                            sessionShots.add(0, shot)
                            activeReelIndex = 0
                        }
                    }
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            }
            speechRecognizer.setRecognitionListener(listener)
            try { speechRecognizer.startListening(intent) } catch (_: Exception) {}
        }
        onDispose {
            try {
                speechRecognizer?.stopListening()
                speechRecognizer?.destroy()
            } catch (_: Exception) {}
        }
    }

    // Clear focus ring after 1.5s
    LaunchedEffect(focusPoint) {
        if (focusPoint != null) {
            delay(1500L)
            focusPoint = null
        }
    }

    // Clear flash overlay
    LaunchedEffect(flashEffect) {
        if (flashEffect) {
            delay(150L)
            flashEffect = false
        }
    }

    // Auto-Shutter Countdown
    LaunchedEffect(isAligned, autoShutterEnabled, showReelViewer) {
        if (isAligned && autoShutterEnabled && !showReelViewer) {
            for (i in 3 downTo 1) {
                countdown = i
                delay(500L)
            }
            countdown = 0
            flashEffect = true
            captureShot(context, cameraController, effectiveFilter, bokehEnabled) { shot ->
                sessionShots.add(0, shot)
                activeReelIndex = 0
            }
            delay(2200L)
        } else {
            countdown = 0
        }
    }

    val effectList = listOf(
        "AUTO", "NATURAL", "WARM FOOD", "SOFT PORTRAIT",
        "VIVID LANDSCAPE", "B&W NOIR", "VINTAGE FILM", "COOL CYBER"
    )

    BoxWithConstraints(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        val screenWidth = constraints.maxWidth.toFloat()
        val screenHeight = constraints.maxHeight.toFloat()

        // Re-bind AI analyzer whenever screen dimensions, framing mode, or smile trigger changes
        LaunchedEffect(screenWidth, screenHeight, framingMode, smileTriggerEnabled) {
            setupAIAnalyzer(
                context = context,
                controller = cameraController,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                framingMode = framingMode,
                requireSmile = smileTriggerEnabled,
                onUpdate = { text, aligned, box, suggestedFilter ->
                    guidanceText = text
                    isAligned = aligned
                    subjectBox = box
                    aiSuggestedFilter = suggestedFilter
                }
            )
        }

        // 1. Live Camera Feed + Tap to Focus
        AndroidView(
            factory = { ctx ->
                PreviewView(ctx).apply {
                    controller = cameraController
                    previewViewRef = this
                }
            },
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        focusPoint = offset
                        previewViewRef?.let { pv ->
                            val factory = pv.meteringPointFactory
                            val point = factory.createPoint(offset.x, offset.y)
                            val action = FocusMeteringAction.Builder(point).build()
                            cameraController.cameraControl?.startFocusAndMetering(action)
                        }
                    }
                }
        )

        // 2. Live Preview Color Grade Tint Overlay
        val liveTint = when (effectiveFilter) {
            "WARM FOOD" -> Color(0x26FF9800)
            "SOFT PORTRAIT" -> Color(0x1FF8BBD0)
            "VIVID LANDSCAPE" -> Color(0x1F00E5FF)
            "B&W NOIR" -> Color(0x55121212)
            "VINTAGE FILM" -> Color(0x2E795548)
            "COOL CYBER" -> Color(0x293D5AFE)
            else -> Color.Transparent
        }
        if (liveTint != Color.Transparent) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(liveTint)
            )
        }

        // 3. Visual Aiming Overlay + Horizon Level + Focus Box
        Canvas(modifier = Modifier.fillMaxSize()) {
            val targetX = when (framingMode) {
                "LEFT 1/3" -> size.width * 0.34f
                "CENTER" -> size.width * 0.50f
                else -> size.width * 0.66f
            }
            val targetY = size.height * 0.50f
            val ringColor = if (isAligned) Color(0xFF4CAF50) else Color.White

            // Target Ring
            drawCircle(
                color = ringColor,
                radius = 44f,
                center = Offset(targetX, targetY),
                style = Stroke(width = 6f)
            )

            // Subject Box & Guide Line
            subjectBox?.let { box ->
                drawRect(
                    color = ringColor.copy(alpha = 0.75f),
                    topLeft = Offset(box.left, box.top),
                    size = Size(box.width(), box.height()),
                    style = Stroke(width = 4f)
                )
                drawLine(
                    color = ringColor,
                    start = Offset(box.centerX(), box.centerY()),
                    end = Offset(targetX, targetY),
                    strokeWidth = 4f
                )
            }

            // Horizon Level Line in Center
            val isLevel = abs(rollDegrees) < 2.5f
            val levelColor = if (isLevel) Color(0xFF4CAF50) else Color.White.copy(alpha = 0.5f)
            val cx = size.width / 2f
            val cy = size.height / 2f
            drawLine(
                color = levelColor,
                start = Offset(cx - 70f, cy),
                end = Offset(cx + 70f, cy),
                strokeWidth = 3f
            )

            // Tap-to-Focus Ring
            focusPoint?.let { pt ->
                drawRect(
                    color = Color.Yellow,
                    topLeft = Offset(pt.x - 55f, pt.y - 55f),
                    size = Size(110f, 110f),
                    style = Stroke(width = 4f)
                )
            }
        }

        // 4. Top HUD: Mode Toggles + AI Guidance Pill
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(top = 38.dp, start = 12.dp, end = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
            ) {
                SmallTogglePill("Spot: $framingMode", true) {
                    framingMode = when (framingMode) {
                        "RIGHT 1/3" -> "CENTER"
                        "CENTER" -> "LEFT 1/3"
                        else -> "RIGHT 1/3"
                    }
                }
                SmallTogglePill(if (smileTriggerEnabled) "Smile: ON" else "Smile: OFF", smileTriggerEnabled) {
                    smileTriggerEnabled = !smileTriggerEnabled
                }
                SmallTogglePill(if (bokehEnabled) "Bokeh: ON" else "Bokeh: OFF", bokehEnabled) {
                    bokehEnabled = !bokehEnabled
                }
                SmallTogglePill(if (voiceShutterEnabled) "Voice: ON" else "Voice: OFF", voiceShutterEnabled) {
                    voiceShutterEnabled = !voiceShutterEnabled
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Surface(
                color = if (isAligned) Color(0xFF1B5E20) else Color.Black.copy(alpha = 0.72f),
                shape = RoundedCornerShape(24.dp)
            ) {
                Text(
                    text = if (countdown > 0) "Snapping in $countdown..." else guidanceText,
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp)
                )
            }
        }

        // 5. Right-Side Brightness (+ / -) & Zoom (1x / 2x / 4x) Controls
        Column(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SmallTogglePill("☀+", false) {
                val range = cameraController.cameraInfo?.exposureState?.exposureCompensationRange
                if (range != null && exposureIndex < range.upper) {
                    exposureIndex += 1
                    cameraController.cameraControl?.setExposureCompensationIndex(exposureIndex)
                }
            }
            SmallTogglePill("☀−", false) {
                val range = cameraController.cameraInfo?.exposureState?.exposureCompensationRange
                if (range != null && exposureIndex > range.lower) {
                    exposureIndex -= 1
                    cameraController.cameraControl?.setExposureCompensationIndex(exposureIndex)
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            listOf(1f, 2f, 4f).forEach { z ->
                SmallTogglePill("${z.toInt()}x", zoomRatio == z) {
                    zoomRatio = z
                    cameraController.setZoomRatio(z)
                }
            }
        }

        // 6. Bottom Controls: Effect Selector Strip + Reel Thumbnail + Shutter + Flip
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.65f))
                .padding(top = 10.dp, bottom = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Live Effects Strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                effectList.forEach { effect ->
                    val label = if (effect == "AUTO") "AUTO ($aiSuggestedFilter)" else effect
                    SmallTogglePill(label, selectedEffectMode == effect) {
                        selectedEffectMode = effect
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // In-App Reel Thumbnail
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.DarkGray)
                        .border(2.dp, Color.White, RoundedCornerShape(12.dp))
                        .clickable {
                            if (sessionShots.isNotEmpty()) {
                                activeReelIndex = 0
                                showReelViewer = true
                            } else {
                                Toast.makeText(context, "No photos taken yet", Toast.LENGTH_SHORT).show()
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    val latest = sessionShots.firstOrNull()
                    if (latest != null) {
                        val previewBmp = remember(latest) {
                            applyColorFilter(latest.rawBitmap, latest.appliedFilter)
                        }
                        Image(
                            bitmap = previewBmp.asImageBitmap(),
                            contentDescription = "Reel",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Text("REEL", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }

                // Auto-Snap Toggle
                SmallTogglePill(
                    text = if (autoShutterEnabled) "Auto: ON" else "Auto: OFF",
                    active = autoShutterEnabled
                ) {
                    autoShutterEnabled = !autoShutterEnabled
                }

                // Shutter Button
                Button(
                    onClick = {
                        flashEffect = true
                        captureShot(context, cameraController, effectiveFilter, bokehEnabled) { shot ->
                            sessionShots.add(0, shot)
                            activeReelIndex = 0
                        }
                    },
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White),
                    modifier = Modifier.size(68.dp)
                ) {}

                // Flip Front/Back Camera
                SmallTogglePill("Flip", false) {
                    isFrontCamera = !isFrontCamera
                    cameraController.cameraSelector = if (isFrontCamera) {
                        CameraSelector.DEFAULT_FRONT_CAMERA
                    } else {
                        CameraSelector.DEFAULT_BACK_CAMERA
                    }
                }
            }
        }

        // Flash Overlay
        if (flashEffect) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.White.copy(alpha = 0.85f))
            )
        }

        // 7. Full-Screen In-App Photo Reel & Post-Capture Editor
        if (showReelViewer && sessionShots.isNotEmpty()) {
            val safeIndex = activeReelIndex.coerceIn(0, sessionShots.lastIndex)
            val currentShot = sessionShots[safeIndex]
            var editFilter by remember(currentShot.id) { mutableStateOf(currentShot.appliedFilter) }
            val editedBitmap = remember(currentShot.id, editFilter) {
                applyColorFilter(currentShot.rawBitmap, editFilter)
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
            ) {
                Image(
                    bitmap = editedBitmap.asImageBitmap(),
                    contentDescription = "Captured Photo",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = 60.dp, bottom = 190.dp)
                )

                // Top Bar: Close + Counter + Delete
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .padding(top = 36.dp, start = 16.dp, end = 16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SmallTogglePill("✕ Back", false) {
                        showReelViewer = false
                    }
                    Text(
                        text = "${safeIndex + 1} / ${sessionShots.size}",
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    )
                    SmallTogglePill("Delete", false) {
                        sessionShots.removeAt(safeIndex)
                        if (sessionShots.isEmpty()) {
                            showReelViewer = false
                        } else {
                            activeReelIndex = safeIndex.coerceAtMost(sessionShots.lastIndex)
                        }
                    }
                }

                // Bottom Editor Controls: Filmstrip + Effects + Save
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.85f))
                        .padding(top = 10.dp, bottom = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    // Filmstrip Thumbnails
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        sessionShots.forEachIndexed { idx, item ->
                            val borderCol = if (idx == safeIndex) Color.Yellow else Color.Gray
                            Image(
                                bitmap = item.rawBitmap.asImageBitmap(),
                                contentDescription = "Thumb",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .border(2.dp, borderCol, RoundedCornerShape(8.dp))
                                    .clickable { activeReelIndex = idx }
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    // Post-Capture Effect Picker
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        effectList.filter { it != "AUTO" }.forEach { eff ->
                            SmallTogglePill(eff, editFilter == eff) {
                                editFilter = eff
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Button(
                        onClick = {
                            saveBitmapToGallery(context, editedBitmap, editFilter)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32))
                    ) {
                        Text("Save Copy to Gallery ($editFilter)", color = Color.White)
                    }
                }
            }
        }
    }
}

@Composable
private fun SmallTogglePill(text: String, active: Boolean, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (active) Color(0xFF1B5E20) else Color.Black.copy(alpha = 0.65f),
            contentColor = Color.White
        )
    ) {
        Text(text = text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

private fun setupAIAnalyzer(
    context: Context,
    controller: LifecycleCameraController,
    screenWidth: Float,
    screenHeight: Float,
    framingMode: String,
    requireSmile: Boolean,
    onUpdate: (String, Boolean, RectF?, String) -> Unit
) {
    val objectDetector = ObjectDetection.getClient(
        ObjectDetectorOptions.Builder()
            .setDetectorMode(ObjectDetectorOptions.STREAM_MODE)
            .build()
    )

    val sceneLabeler = ImageLabeling.getClient(
        ImageLabelerOptions.Builder()
            .setConfidenceThreshold(0.70f)
            .build()
    )

    val faceDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
            .build()
    )

    val executor = ContextCompat.getMainExecutor(context)

    val analyzer = MlKitAnalyzer(
        listOf(objectDetector, sceneLabeler, faceDetector),
        ImageAnalysis.COORDINATE_SYSTEM_VIEW_REFERENCED,
        executor
    ) { result ->
        val labels = result.getValue(sceneLabeler)?.map { it.text.lowercase() }.orEmpty()
        val faces = result.getValue(faceDetector).orEmpty()

        val suggestedFilter = when {
            faces.isNotEmpty() || labels.any { it in listOf("person", "smile", "selfie", "face", "portrait") } -> "SOFT PORTRAIT"
            labels.any { it in listOf("food", "dish", "cuisine", "drink", "meal") } -> "WARM FOOD"
            labels.any { it in listOf("sky", "mountain", "nature", "beach", "plant") } -> "VIVID LANDSCAPE"
            else -> "NATURAL"
        }

        val targetBox: RectF? = when {
            faces.isNotEmpty() -> RectF(faces.first().boundingBox)
            else -> result.getValue(objectDetector)?.firstOrNull()?.let { RectF(it.boundingBox) }
        }

        if (targetBox == null) {
            onUpdate("Point camera at a subject", false, null, suggestedFilter)
        } else {
            val idealX = when (framingMode) {
                "LEFT 1/3" -> screenWidth * 0.34f
                "CENTER" -> screenWidth * 0.50f
                else -> screenWidth * 0.66f
            }
            val idealY = screenHeight * 0.50f
            val tolerance = screenWidth * 0.09f

            val diffX = targetBox.centerX() - idealX
            val diffY = targetBox.centerY() - idealY
            val positionGood = abs(diffX) < tolerance && abs(diffY) < tolerance

            val everyoneSmilingAndOpen = if (requireSmile && faces.isNotEmpty()) {
                faces.all { face ->
                    val smile = face.smilingProbability ?: 0f
                    val leftEye = face.leftEyeOpenProbability ?: 1f
                    val rightEye = face.rightEyeOpenProbability ?: 1f
                    smile > 0.65f && leftEye > 0.5f && rightEye > 0.5f
                }
            } else {
                true
            }

            val (hint, aligned) = when {
                positionGood && !everyoneSmilingAndOpen -> "Framed! Smile & open eyes 😊" to false
                positionGood && everyoneSmilingAndOpen -> "Perfect! Hold steady..." to true
                diffX > tolerance -> "Move camera right ➔" to false
                diffX < -tolerance -> "⬅ Move camera left" to false
                diffY > tolerance -> "Tilt camera down ⬇" to false
                else -> "Tilt camera up ⬆" to false
            }

            onUpdate(hint, aligned, targetBox, suggestedFilter)
        }
    }

    controller.setImageAnalysisAnalyzer(executor, analyzer)
}

private fun captureShot(
    context: Context,
    controller: LifecycleCameraController,
    filterType: String,
    applyBokeh: Boolean,
    onCaptured: (CapturedShot) -> Unit
) {
    val executor = ContextCompat.getMainExecutor(context)

    controller.takePicture(executor, object : ImageCapture.OnImageCapturedCallback() {
        override fun onCaptureSuccess(image: ImageProxy) {
            val rawBitmap = image.toBitmap()
            val rotatedBitmap = rotateBitmap(rawBitmap, image.imageInfo.rotationDegrees.toFloat())
            image.close()

            if (applyBokeh) {
                applyPortraitBokeh(rotatedBitmap) { bokehBmp ->
                    val finalBmp = applyColorFilter(bokehBmp, filterType)
                    saveBitmapToGallery(context, finalBmp, filterType)
                    onCaptured(CapturedShot(System.currentTimeMillis(), bokehBmp, filterType, true))
                }
            } else {
                val finalBmp = applyColorFilter(rotatedBitmap, filterType)
                saveBitmapToGallery(context, finalBmp, filterType)
                onCaptured(CapturedShot(System.currentTimeMillis(), rotatedBitmap, filterType, false))
            }
        }

        override fun onError(exception: ImageCaptureException) {
            Toast.makeText(context, "Capture failed: ${exception.message}", Toast.LENGTH_SHORT).show()
        }
    })
}

private fun applyPortraitBokeh(source: Bitmap, onResult: (Bitmap) -> Unit) {
    val options = SelfieSegmenterOptions.Builder()
        .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
        .build()
    val segmenter = Segmentation.getClient(options)
    val inputImage = InputImage.fromBitmap(source, 0)

    segmenter.process(inputImage)
        .addOnSuccessListener { mask ->
            val maskWidth = mask.width
            val maskHeight = mask.height
            val buffer = mask.buffer
            buffer.rewind()

            // Create blurred background by downscaling and upscaling
            val smallW = (source.width / 16).coerceAtLeast(1)
            val smallH = (source.height / 16).coerceAtLeast(1)
            val tiny = Bitmap.createScaledBitmap(source, smallW, smallH, true)
            val blurredBg = Bitmap.createScaledBitmap(tiny, source.width, source.height, true)

            val output = blurredBg.copy(Bitmap.Config.ARGB_8888, true)
            val srcPixels = IntArray(source.width * source.height)
            val outPixels = IntArray(output.width * output.height)
            source.getPixels(srcPixels, 0, source.width, 0, 0, source.width, source.height)
            output.getPixels(outPixels, 0, output.width, 0, 0, output.width, output.height)

            val maskFloats = FloatArray(maskWidth * maskHeight)
            for (i in maskFloats.indices) {
                maskFloats[i] = buffer.float
            }

            for (y in 0 until source.height) {
                val my = (y * maskHeight / source.height).coerceIn(0, maskHeight - 1)
                for (x in 0 until source.width) {
                    val mx = (x * maskWidth / source.width).coerceIn(0, maskWidth - 1)
                    val confidence = maskFloats[my * maskWidth + mx]
                    if (confidence > 0.6f) {
                        val idx = y * source.width + x
                        outPixels[idx] = srcPixels[idx]
                    }
                }
            }
            output.setPixels(outPixels, 0, output.width, 0, 0, output.width, output.height)
            segmenter.close()
            onResult(output)
        }
        .addOnFailureListener {
            segmenter.close()
            onResult(source)
        }
}

private fun applyColorFilter(source: Bitmap, filterType: String): Bitmap {
    val result = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(result)
    val paint = Paint()
    val matrix = ColorMatrix()

    when (filterType) {
        "WARM FOOD" -> {
            matrix.setSaturation(1.35f)
            matrix.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        1.12f, 0f, 0f, 0f, 10f,
                        0f, 1.05f, 0f, 0f, 5f,
                        0f, 0f, 0.90f, 0f, 0f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        }
        "VIVID LANDSCAPE" -> {
            matrix.setSaturation(1.4f)
            val contrast = 1.15f
            val translate = (-0.5f * contrast + 0.5f) * 255f
            matrix.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        contrast, 0f, 0f, 0f, translate,
                        0f, contrast, 0f, 0f, translate,
                        0f, 0f, contrast, 0f, translate,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        }
        "SOFT PORTRAIT" -> {
            matrix.set(
                floatArrayOf(
                    1.05f, 0f, 0f, 0f, 12f,
                    0f, 1.03f, 0f, 0f, 10f,
                    0f, 0f, 1.02f, 0f, 8f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        }
        "B&W NOIR" -> {
            matrix.setSaturation(0f)
            val contrast = 1.25f
            val translate = (-0.5f * contrast + 0.5f) * 255f
            matrix.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        contrast, 0f, 0f, 0f, translate,
                        0f, contrast, 0f, 0f, translate,
                        0f, 0f, contrast, 0f, translate,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        }
        "VINTAGE FILM" -> {
            matrix.setSaturation(0.75f)
            matrix.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        1.10f, 0.08f, 0f, 0f, 14f,
                        0.04f, 1.02f, 0f, 0f, 8f,
                        0f, 0f, 0.82f, 0f, 4f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        }
        "COOL CYBER" -> {
            matrix.setSaturation(1.3f)
            matrix.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        0.92f, 0f, 0.08f, 0f, 0f,
                        0f, 1.04f, 0.06f, 0f, 4f,
                        0.05f, 0.05f, 1.22f, 0f, 14f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        }
        else -> { }
    }

    paint.colorFilter = ColorMatrixColorFilter(matrix)
    canvas.drawBitmap(source, 0f, 0f, paint)
    return result
}

private fun rotateBitmap(bitmap: Bitmap, degrees: Float): Bitmap {
    if (degrees == 0f) return bitmap
    val matrix = Matrix().apply { postRotate(degrees) }
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
}

private fun saveBitmapToGallery(context: Context, bitmap: Bitmap, filterName: String) {
    val cleanFilter = filterName.replace(" ", "_")
    val filename = "AI_Cam_${cleanFilter}_${System.currentTimeMillis()}.jpg"
    val contentValues = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
        put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
        put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/AICamera")
    }

    val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues)
    uri?.let {
        context.contentResolver.openOutputStream(it)?.use { stream ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 95, stream)
        }
        Toast.makeText(context, "Saved with $filterName filter!", Toast.LENGTH_SHORT).show()
    }
}
