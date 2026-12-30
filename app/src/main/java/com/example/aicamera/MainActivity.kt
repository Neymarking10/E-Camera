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
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.MotionEvent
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
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt

data class CapturedPhoto(
    val id: Long,
    val rawBitmap: Bitmap,
    var editedBitmap: Bitmap,
    var filterName: String,
    var bokehEnabled: Boolean,
    var galleryUri: Uri?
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
    var hasPermissions by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
        onResult = { perms ->
            hasPermissions = perms[Manifest.permission.CAMERA] == true
        }
    )

    LaunchedEffect(Unit) {
        if (!hasPermissions) {
            launcher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
        }
    }

    if (hasPermissions) {
        CameraScreen()
    } else {
        Box(modifier = Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            Text("Camera permission is required to run AI Camera.", color = Color.White)
        }
    }
}

@Composable
fun CameraScreen() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    // Framing & AI Guidance States
    var guidanceText by remember { mutableStateOf("Point camera at your subject") }
    var isAligned by remember { mutableStateOf(false) }
    var framingMode by remember { mutableStateOf("RIGHT 1/3") } // CENTER, LEFT 1/3, RIGHT 1/3
    var smileTriggerEnabled by remember { mutableStateOf(true) }
    var smileStatusText by remember { mutableStateOf("") }
    var subjectBox by remember { mutableStateOf<RectF?>(null) }

    // Effect & Bokeh States
    var aiSuggestedFilter by remember { mutableStateOf("NATURAL") }
    var selectedFilterMode by remember { mutableStateOf("AUTO") }
    var portraitBokehEnabled by remember { mutableStateOf(false) }

    // Camera Controls: Auto-Shutter, Voice Shutter, Zoom, Exposure, Focus, Level
    var autoShutterEnabled by remember { mutableStateOf(true) }
    var voiceShutterEnabled by remember { mutableStateOf(false) }
    var countdown by remember { mutableIntStateOf(0) }
    var flashEffect by remember { mutableStateOf(false) }
    var isFrontCamera by remember { mutableStateOf(false) }
    var zoomRatio by remember { mutableFloatStateOf(1f) }
    var exposureIndex by remember { mutableIntStateOf(0) }
    var focusRingOffset by remember { mutableStateOf<Offset?>(null) }
    var tiltAngleDegrees by remember { mutableFloatStateOf(0f) }

    // Multi-Photo In-App Reel States
    val sessionPhotos = remember { mutableStateListOf<CapturedPhoto>() }
    var activePhotoIndex by remember { mutableIntStateOf(0) }
    var showGalleryViewer by remember { mutableStateOf(false) }
    var isProcessingPhoto by remember { mutableStateOf(false) }

    val effectiveFilter = if (selectedFilterMode == "AUTO") aiSuggestedFilter else selectedFilterMode

    val cameraController = remember {
        LifecycleCameraController(context).apply {
            isPinchToZoomEnabled = true
            isTapToFocusEnabled = true
            bindToLifecycle(lifecycleOwner)
        }
    }

    // Horizon Level Sensor (Accelerometer)
    DisposableEffect(Unit) {
        val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val accel = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val x = event.values[0]
                val y = event.values[1]
                val angle = Math.toDegrees(atan2(x.toDouble(), y.toDouble())).toFloat()
                tiltAngleDegrees = angle
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        accel?.let { sensorManager.registerListener(listener, it, SensorManager.SENSOR_DELAY_UI) }
        onDispose { sensorManager.unregisterListener(listener) }
    }

    // Apply Exposure Compensation whenever slider changes
    LaunchedEffect(exposureIndex) {
        cameraController.cameraControl?.setExposureCompensationIndex(exposureIndex)
    }

    // Clear tap-to-focus ring after 1.5s
    LaunchedEffect(focusRingOffset) {
        if (focusRingOffset != null) {
            delay(1500L)
            focusRingOffset = null
        }
    }

    fun triggerCapture() {
        if (isProcessingPhoto) return
        isProcessingPhoto = true
        flashEffect = true
        scope.launch {
            delay(120L)
            flashEffect = false
        }
        captureAndProcessPhoto(
            context = context,
            controller = cameraController,
            filterType = effectiveFilter,
            applyBokeh = portraitBokehEnabled,
            mirrorHorizontal = isFrontCamera
        ) { photo ->
            if (photo != null) {
                sessionPhotos.add(0, photo)
                activePhotoIndex = 0
            }
            isProcessingPhoto = false
        }
    }

    // Voice Shutter ("Cheese" / "Snap" / "Capture")
    DisposableEffect(voiceShutterEnabled, showGalleryViewer) {
        var recognizer: SpeechRecognizer? = null
        if (voiceShutterEnabled && !showGalleryViewer &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(context)
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            }
            fun startListening() {
                try { recognizer?.startListening(intent) } catch (_: Exception) {}
            }
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onError(error: Int) { startListening() }
                override fun onEvent(eventType: Int, params: Bundle?) {}
                override fun onResults(results: Bundle?) {
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                    if (matches.any { it.contains("cheese", true) || it.contains("snap", true) || it.contains("photo", true) }) {
                        triggerCapture()
                    }
                    startListening()
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                    if (matches.any { it.contains("cheese", true) || it.contains("snap", true) }) {
                        triggerCapture()
                    }
                }
            })
            startListening()
        }
        onDispose {
            recognizer?.destroy()
        }
    }

    // Auto-Shutter Timer (Waits for alignment + smile/eyes-open if enabled)
    LaunchedEffect(isAligned, autoShutterEnabled, showGalleryViewer) {
        if (isAligned && autoShutterEnabled && !showGalleryViewer) {
            for (i in 3 downTo 1) {
                countdown = i
                delay(450L)
            }
            countdown = 0
            triggerCapture()
            delay(2200L)
        } else {
            countdown = 0
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        val screenWidth = constraints.maxWidth.toFloat()
        val screenHeight = constraints.maxHeight.toFloat()

        LaunchedEffect(screenWidth, screenHeight, framingMode, smileTriggerEnabled) {
            setupSmartAIAnalyzer(
                context = context,
                controller = cameraController,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                framingMode = framingMode,
                requireSmileAndEyes = smileTriggerEnabled,
                onUpdate = { text, aligned, box, filter, smileInfo ->
                    guidanceText = text
                    isAligned = aligned
                    subjectBox = box
                    aiSuggestedFilter = filter
                    smileStatusText = smileInfo
                }
            )
        }

        // 1. Live Camera Feed + Tap-to-Focus
        AndroidView(
            factory = { ctx ->
                PreviewView(ctx).apply {
                    controller = cameraController
                    setOnTouchListener { _, event ->
                        if (event.action == MotionEvent.ACTION_UP) {
                            focusRingOffset = Offset(event.x, event.y)
                            val factory = meteringPointFactory
                            val point = factory.createPoint(event.x, event.y)
                            val action = FocusMeteringAction.Builder(point).build()
                            cameraController.cameraControl?.startFocusAndMetering(action)
                        }
                        false
                    }
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        // 2. Live Color Filter Tint Overlay (Real-time visual preview on viewfinder)
        val liveTintColor = when (effectiveFilter) {
            "WARM FOOD" -> Color(0x28FF8C00)
            "VIVID LANDSCAPE" -> Color(0x1E00C853)
            "SOFT PORTRAIT" -> Color(0x20FFB6C1)
            "B&W NOIR" -> Color(0x55222222)
            "VINTAGE FILM" -> Color(0x30C89646)
            "COOL CYBER" -> Color(0x2800B0FF)
            else -> Color.Transparent
        }
        if (liveTintColor != Color.Transparent) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(liveTintColor)
            )
        }

        // 3. Aiming Target + Subject Box + Level Horizon Line + Focus Ring
        Canvas(modifier = Modifier.fillMaxSize()) {
            val targetX = when (framingMode) {
                "LEFT 1/3" -> size.width * 0.34f
                "CENTER" -> size.width * 0.50f
                else -> size.width * 0.66f
            }
            val targetY = size.height * 0.46f
            val ringColor = if (isAligned) Color(0xFF4CAF50) else Color.White

            // Horizon Level Line in center of screen
            val isLevel = abs(tiltAngleDegrees) < 2.2f
            val levelColor = if (isLevel) Color(0xFF4CAF50) else Color.White.copy(alpha = 0.45f)
            rotate(degrees = -tiltAngleDegrees, pivot = Offset(size.width / 2f, size.height / 2f)) {
                drawLine(
                    color = levelColor,
                    start = Offset(size.width * 0.35f, size.height / 2f),
                    end = Offset(size.width * 0.65f, size.height / 2f),
                    strokeWidth = if (isLevel) 5f else 3f
                )
            }

            // Ideal Framing Target Circle
            drawCircle(
                color = ringColor,
                radius = 44f,
                center = Offset(targetX, targetY),
                style = Stroke(width = 6f)
            )

            // Detected Subject Box & Guide Line
            subjectBox?.let { box ->
                drawRect(
                    color = ringColor.copy(alpha = 0.7f),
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

            // Tap-to-Focus Yellow Square
            focusRingOffset?.let { pt ->
                drawRect(
                    color = Color(0xFFFFD60A),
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
                .padding(top = 38.dp, horizontal = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Quick Feature Toggles Row: Framing Spot | Smile Trigger | Bokeh | Voice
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
                SmallTogglePill(if (portraitBokehEnabled) "Bokeh: ON" else "Bokeh: OFF", portraitBokehEnabled) {
                    portraitBokehEnabled = !portraitBokehEnabled
                }
                SmallTogglePill(if (voiceShutterEnabled) "Voice: ON" else "Voice: OFF", voiceShutterEnabled) {
                    voiceShutterEnabled = !voiceShutterEnabled
                    if (voiceShutterEnabled) {
                        Toast.makeText(context, "Say 'Cheese' or 'Snap' to take a photo!", Toast.LENGTH_SHORT).show()
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Active Effect Badge
            Surface(
                color = Color.Black.copy(alpha = 0.65f),
                shape = RoundedCornerShape(20.dp)
            ) {
                val badge = if (selectedFilterMode == "AUTO") "AI Effect: $aiSuggestedFilter" else "Effect: $selectedFilterMode"
                Text(
                    text = if (smileStatusText.isNotEmpty()) "$badge • $smileStatusText" else badge,
                    color = Color(0xFFFFD60A),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 5.dp)
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Main Guidance Pill
            Surface(
                color = if (isAligned) Color(0xFF1B5E20) else Color.Black.copy(alpha = 0.78f),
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

        // 5. Right-Side Vertical Brightness (Exposure) Slider
        Column(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 8.dp)
                .background(Color.Black.copy(alpha = 0.45f), RoundedCornerShape(20.dp))
                .padding(vertical = 8.dp, horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("☀️", fontSize = 14.sp)
            IconButton(
                onClick = { exposureIndex = (exposureIndex + 2).coerceAtMost(8) },
                modifier = Modifier.size(32.dp)
            ) {
                Text("+", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            }
            Text(
                text = if (exposureIndex > 0) "+$exposureIndex" else "$exposureIndex",
                color = Color(0xFFFFD60A),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
            IconButton(
                onClick = { exposureIndex = (exposureIndex - 2).coerceAtLeast(-8) },
                modifier = Modifier.size(32.dp)
            ) {
                Text("−", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            }
        }

        // 6. Bottom Controls: Zoom Bar + Effect Selector + Reel Thumbnail + Shutter + Flip
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.6f))
                .padding(top = 8.dp, bottom = 30.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Zoom Quick Pills (1x, 2x, 4x)
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                listOf(1f to "1x", 2f to "2x", 4f to "4x").forEach { (z, label) ->
                    val selected = abs(zoomRatio - z) < 0.2f
                    Surface(
                        color = if (selected) Color(0xFFFFD60A) else Color.Black.copy(alpha = 0.6f),
                        shape = CircleShape,
                        modifier = Modifier.clickable {
                            zoomRatio = z
                            cameraController.cameraControl?.setZoomRatio(z)
                        }
                    ) {
                        Text(
                            text = label,
                            color = if (selected) Color.Black else Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Scrollable Effect Selector Bar
            val filterOptions = listOf(
                "AUTO", "NATURAL", "WARM FOOD", "SOFT PORTRAIT",
                "VIVID LANDSCAPE", "B&W NOIR", "VINTAGE FILM", "COOL CYBER"
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                filterOptions.forEach { mode ->
                    val isSelected = selectedFilterMode == mode
                    Surface(
                        color = if (isSelected) Color(0xFFD96B38) else Color.DarkGray.copy(alpha = 0.8f),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.clickable { selectedFilterMode = mode }
                    ) {
                        Text(
                            text = mode,
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Bottom Action Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Multi-Photo In-App Reel Thumbnail
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.DarkGray)
                        .border(2.dp, Color.White, RoundedCornerShape(12.dp))
                        .clickable(enabled = sessionPhotos.isNotEmpty()) {
                            activePhotoIndex = 0
                            showGalleryViewer = true
                        },
                    contentAlignment = Alignment.Center
                ) {
                    if (sessionPhotos.isNotEmpty()) {
                        Image(
                            bitmap = sessionPhotos[0].editedBitmap.asImageBitmap(),
                            contentDescription = "Session Reel",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                        Surface(
                            color = Color(0xFFD96B38),
                            shape = CircleShape,
                            modifier = Modifier.align(Alignment.TopEnd).padding(2.dp)
                        ) {
                            Text(
                                text = "${sessionPhotos.size}",
                                color = Color.White,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 4.dp)
                            )
                        }
                    } else {
                        Text("REEL", color = Color.LightGray, fontSize = 11.sp)
                    }
                }

                // Auto-Snap Toggle
                FilterChip(
                    selected = autoShutterEnabled,
                    onClick = { autoShutterEnabled = !autoShutterEnabled },
                    label = { Text(if (autoShutterEnabled) "Auto: ON" else "Auto: OFF", fontSize = 12.sp) }
                )

                // Manual Shutter Button
                Button(
                    onClick = { triggerCapture() },
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White),
                    modifier = Modifier.size(68.dp)
                ) {}

                // Flip Front/Back Camera
                OutlinedButton(
                    onClick = {
                        isFrontCamera = !isFrontCamera
                        cameraController.cameraSelector = if (isFrontCamera) {
                            CameraSelector.DEFAULT_FRONT_CAMERA
                        } else {
                            CameraSelector.DEFAULT_BACK_CAMERA
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Flip", color = Color.White, fontSize = 12.sp)
                }
            }
        }

        // Shutter Flash
        if (flashEffect) {
            Box(modifier = Modifier.fillMaxSize().background(Color.White.copy(alpha = 0.8f)))
        }

        // 7. IN-APP MULTI-PHOTO REEL VIEWER, EDITOR & DELETE
        if (showGalleryViewer && sessionPhotos.isNotEmpty()) {
            val currentPhoto = sessionPhotos[activePhotoIndex.coerceIn(0, sessionPhotos.lastIndex)]
            var viewerFilter by remember(currentPhoto.id) { mutableStateOf(currentPhoto.filterName) }
            var viewerBokeh by remember(currentPhoto.id) { mutableStateOf(currentPhoto.bokehEnabled) }
            var viewerBitmap by remember(currentPhoto.id) { mutableStateOf(currentPhoto.editedBitmap) }

            Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
                Image(
                    bitmap = viewerBitmap.asImageBitmap(),
                    contentDescription = "Photo Preview",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = 86.dp, bottom = 190.dp)
                )

                // Top Bar: Back | Delete | Save Edit
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .padding(top = 38.dp, start = 14.dp, end = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = { showGalleryViewer = false },
                        colors = ButtonDefaults.buttonColors(containerColor = Color.DarkGray)
                    ) {
                        Text("← Cam", color = Color.White)
                    }

                    Button(
                        onClick = {
                            currentPhoto.galleryUri?.let { uri ->
                                try { context.contentResolver.delete(uri, null, null) } catch (_: Exception) {}
                            }
                            sessionPhotos.removeAt(activePhotoIndex)
                            Toast.makeText(context, "Photo deleted", Toast.LENGTH_SHORT).show()
                            if (sessionPhotos.isEmpty()) {
                                showGalleryViewer = false
                            } else {
                                activePhotoIndex = activePhotoIndex.coerceIn(0, sessionPhotos.lastIndex)
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB71C1C))
                    ) {
                        Text("Delete", color = Color.White)
                    }

                    Button(
                        onClick = {
                            val newUri = saveBitmapToGallery(context, viewerBitmap, viewerFilter)
                            currentPhoto.editedBitmap = viewerBitmap
                            currentPhoto.filterName = viewerFilter
                            currentPhoto.bokehEnabled = viewerBokeh
                            currentPhoto.galleryUri = newUri
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD96B38))
                    ) {
                        Text("Save Edit", color = Color.White, fontWeight = FontWeight.Bold)
                    }
                }

                // Bottom Controls: Session Filmstrip + Bokeh Toggle + Effect Switcher
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(Color(0xFF141414))
                        .padding(vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    // Swipeable / Clickable Session Filmstrip
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        sessionPhotos.forEachIndexed { idx, item ->
                            val isCurrent = idx == activePhotoIndex
                            Image(
                                bitmap = item.editedBitmap.asImageBitmap(),
                                contentDescription = "Thumb $idx",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(52.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .border(
                                        width = if (isCurrent) 3.dp else 1.dp,
                                        color = if (isCurrent) Color(0xFFFFD60A) else Color.Gray,
                                        shape = RoundedCornerShape(8.dp)
                                    )
                                    .clickable { activePhotoIndex = idx }
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    // Post-Capture Bokeh Toggle
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SmallTogglePill(
                            text = if (viewerBokeh) "Portrait Blur: ON" else "Portrait Blur: OFF",
                            active = viewerBokeh
                        ) {
                            viewerBokeh = !viewerBokeh
                            scope.launch {
                                val base = if (viewerBokeh) {
                                    applyPortraitBokeh(currentPhoto.rawBitmap)
                                } else {
                                    currentPhoto.rawBitmap
                                }
                                viewerBitmap = applyColorFilter(base, viewerFilter)
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    // Effect Selector
                    val editEffects = listOf(
                        "NATURAL", "WARM FOOD", "SOFT PORTRAIT",
                        "VIVID LANDSCAPE", "B&W NOIR", "VINTAGE FILM", "COOL CYBER"
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        editEffects.forEach { fx ->
                            val active = viewerFilter == fx
                            Surface(
                                color = if (active) Color(0xFFD96B38) else Color.DarkGray,
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier.clickable {
                                    viewerFilter = fx
                                    scope.launch {
                                        val base = if (viewerBokeh) {
                                            applyPortraitBokeh(currentPhoto.rawBitmap)
                                        } else {
                                            currentPhoto.rawBitmap
                                        }
                                        viewerBitmap = applyColorFilter(base, fx)
                                    }
                                }
                            ) {
                                Text(
                                    text = fx,
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SmallTogglePill(text: String, active: Boolean, onClick: () -> Unit) {
    Surface(
        color = if (active) Color(0xFFD96B38) else Color.Black.copy(alpha = 0.65f),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.clickable { onClick() }
    ) {
        Text(
            text = text,
            color = Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
        )
    }
}

// --- AI ANALYZER: SUBJECT TRACKING + SCENE FILTER + SMILE & EYES-OPEN CHECK ---
private fun setupSmartAIAnalyzer(
    context: Context,
    controller: LifecycleCameraController,
    screenWidth: Float,
    screenHeight: Float,
    framingMode: String,
    requireSmileAndEyes: Boolean,
    onUpdate: (String, Boolean, RectF?, String, String) -> Unit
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

        val filter = when {
            faces.isNotEmpty() -> "SOFT PORTRAIT"
            labels.any { it in listOf("food", "dish", "cuisine", "drink", "meal") } -> "WARM FOOD"
            labels.any { it in listOf("sky", "mountain", "nature", "beach", "plant") } -> "VIVID LANDSCAPE"
            else -> "NATURAL"
        }

        // Prioritize detected face box if present, otherwise main object box
        val targetBox: RectF? = when {
            faces.isNotEmpty() -> RectF(faces.first().boundingBox)
            else -> result.getValue(objectDetector)?.firstOrNull()?.let { RectF(it.boundingBox) }
        }

        if (targetBox == null) {
            onUpdate("Point camera at a subject", false, null, filter, "")
            return@MlKitAnalyzer
        }

        val idealX = when (framingMode) {
            "LEFT 1/3" -> screenWidth * 0.34f
            "CENTER" -> screenWidth * 0.50f
            else -> screenWidth * 0.66f
        }
        val idealY = screenHeight * 0.46f
        val tolerance = screenWidth * 0.09f

        val diffX = targetBox.centerX() - idealX
        val diffY = targetBox.centerY() - idealY
        val positionAligned = abs(diffX) < tolerance && abs(diffY) < tolerance

        // Check smile and open eyes when faces are detected
        var smileReady = true
        var smileNote = ""
        if (faces.isNotEmpty() && requireSmileAndEyes) {
            val smiling = faces.all { (it.smilingProbability ?: 0f) > 0.55f }
            val eyesOpen = faces.all {
                (it.leftEyeOpenProbability ?: 1f) > 0.45f &&
                    (it.rightEyeOpenProbability ?: 1f) > 0.45f
            }
            smileReady = smiling && eyesOpen
            smileNote = when {
                !eyesOpen -> "Eyes closed"
                !smiling -> "Waiting for smile 😊"
                else -> "Great smile! ✨"
            }
        }

        val (hint, fullyAligned) = when {
            !positionAligned && diffX > tolerance -> "Move camera right ➔" to false
            !positionAligned && diffX < -tolerance -> "⬅ Move camera left" to false
            !positionAligned && diffY > tolerance -> "Tilt camera down ⬇" to false
            !positionAligned -> "Tilt camera up ⬆" to false
            !smileReady -> "Framed! Now smile 😊" to false
            else -> "Perfect! Hold still..." to true
        }

        onUpdate(hint, fullyAligned, targetBox, filter, smileNote)
    }

    controller.setImageAnalysisAnalyzer(executor, analyzer)
}

// --- CAPTURE + OPTIONAL PORTRAIT BOKEH + COLOR EFFECT + GALLERY SAVE ---
private fun captureAndProcessPhoto(
    context: Context,
    controller: LifecycleCameraController,
    filterType: String,
    applyBokeh: Boolean,
    mirrorHorizontal: Boolean,
    onDone: (CapturedPhoto?) -> Unit
) {
    val executor = ContextCompat.getMainExecutor(context)

    controller.takePicture(executor, object : ImageCapture.OnImageCapturedCallback() {
        override fun onCaptureSuccess(image: ImageProxy) {
            val rawBitmap = image.toBitmap()
            val oriented = transformBitmap(
                rawBitmap,
                image.imageInfo.rotationDegrees.toFloat(),
                mirrorHorizontal
            )
            image.close()

            kotlinx.coroutines.CoroutineScope(Dispatchers.Default).launch {
                val bokehApplied = if (applyBokeh) applyPortraitBokeh(oriented) else oriented
                val finalBitmap = applyColorFilter(bokehApplied, filterType)
                withContext(Dispatchers.Main) {
                    val uri = saveBitmapToGallery(context, finalBitmap, filterType)
                    onDone(
                        CapturedPhoto(
                            id = System.currentTimeMillis(),
                            rawBitmap = oriented,
                            editedBitmap = finalBitmap,
                            filterName = filterType,
                            bokehEnabled = applyBokeh,
                            galleryUri = uri
                        )
                    )
                }
            }
        }

        override fun onError(exception: ImageCaptureException) {
            Toast.makeText(context, "Capture failed: ${exception.message}", Toast.LENGTH_SHORT).show()
            onDone(null)
        }
    })
}

// --- DSLR PORTRAIT BOKEH USING ML KIT SELFIE SEGMENTATION ---
private suspend fun applyPortraitBokeh(source: Bitmap): Bitmap = withContext(Dispatchers.Default) {
    try {
        val options = SelfieSegmenterOptions.Builder()
            .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
            .build()
        val segmenter = Segmentation.getClient(options)
        val inputImage = InputImage.fromBitmap(source, 0)
        val mask = Tasks.await(segmenter.process(inputImage))

        val maskWidth = mask.width
        val maskHeight = mask.height
        val buffer = mask.buffer
        buffer.rewind()

        val maskColors = IntArray(maskWidth * maskHeight)
        for (i in 0 until maskWidth * maskHeight) {
            val confidence = buffer.float
            val alpha = (confidence * 255f).roundToInt().coerceIn(0, 255)
            maskColors[i] = (alpha shl 24) or 0x00FFFFFF
        }

        val maskBitmap = Bitmap.createBitmap(maskColors, maskWidth, maskHeight, Bitmap.Config.ARGB_8888)
        val scaledMask = Bitmap.createScaledBitmap(maskBitmap, source.width, source.height, true)

        // Create blurred background by downscaling and upscaling smoothly
        val smallW = (source.width / 16).coerceAtLeast(1)
        val smallH = (source.height / 16).coerceAtLeast(1)
        val tiny = Bitmap.createScaledBitmap(source, smallW, smallH, true)
        val blurredBg = Bitmap.createScaledBitmap(tiny, source.width, source.height, true)

        // Extract sharp foreground person using mask
        val fgLayer = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val fgCanvas = Canvas(fgLayer)
        val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        fgCanvas.drawBitmap(source, 0f, 0f, maskPaint)
        maskPaint.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        fgCanvas.drawBitmap(scaledMask, 0f, 0f, maskPaint)

        // Composite sharp person onto blurred background
        val output = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val outCanvas = Canvas(output)
        outCanvas.drawBitmap(blurredBg, 0f, 0f, null)
        outCanvas.drawBitmap(fgLayer, 0f, 0f, null)
        output
    } catch (_: Exception) {
        source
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
            matrix.setSaturation(0.85f)
            matrix.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        1.10f, 0.08f, 0f, 0f, 14f,
                        0.04f, 1.02f, 0f, 0f, 8f,
                        0f, 0f, 0.82f, 0f, 12f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        }
        "COOL CYBER" -> {
            matrix.setSaturation(1.25f)
            matrix.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        0.92f, 0f, 0.05f, 0f, 0f,
                        0f, 1.04f, 0.05f, 0f, 4f,
                        0.05f, 0.08f, 1.20f, 0f, 14f,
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

private fun transformBitmap(bitmap: Bitmap, degrees: Float, mirror: Boolean): Bitmap {
    val matrix = Matrix()
    if (degrees != 0f) matrix.postRotate(degrees)
    if (mirror) matrix.postScale(-1f, 1f)
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
}

private fun saveBitmapToGallery(context: Context, bitmap: Bitmap, filterName: String): Uri? {
    val cleanFilter = filterName.replace(" ", "_").replace("&", "AND")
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
        Toast.makeText(context, "Saved ($filterName)!", Toast.LENGTH_SHORT).show()
    }
    return uri
}
