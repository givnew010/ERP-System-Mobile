package com.example.ui.components

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.mlkit.vision.MlKitAnalyzer
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.ui.theme.CreditGreen
import com.example.ui.theme.DebitCrimson
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode

data class BarcodeScanFeedback(
    val success: Boolean,
    val message: String
)

@Composable
fun BarcodeScannerDialog(
    title: String = "مسح الباركود",
    subtitle: String = "وجّه الكاميرا نحو باركود المنتج لإضافته تلقائياً",
    allowContinuousMode: Boolean = true,
    onDismiss: () -> Unit,
    onBarcodeScanned: (String) -> BarcodeScanFeedback
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val haptic = LocalHapticFeedback.current
    val latestOnScanned by rememberUpdatedState(onBarcodeScanned)

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var permissionRequestedOnce by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
        permissionRequestedOnce = true
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    var continuousMode by remember { mutableStateOf(false) }
    var torchEnabled by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<BarcodeScanFeedback?>(null) }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var manualBarcode by remember { mutableStateOf("") }
    var showManualInput by remember { mutableStateOf(false) }

    var lastScannedCode by remember { mutableStateOf("") }
    var lastScannedTimeMs by remember { mutableLongStateOf(0L) }
    var closedBySingleScan by remember { mutableStateOf(false) }

    fun handleDetectedCode(rawCode: String) {
        val code = rawCode.trim()
        if (code.isBlank() || closedBySingleScan) return

        val now = SystemClock.elapsedRealtime()
        if (code == lastScannedCode && (now - lastScannedTimeMs) < 1600L) {
            return
        }
        lastScannedCode = code
        lastScannedTimeMs = now

        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        val result = latestOnScanned(code)
        feedback = result

        if (result.success && !continuousMode) {
            closedBySingleScan = true
            onDismiss()
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false
        )
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = Color(0xFF0B1110)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
            ) {
                if (hasCameraPermission && cameraError == null) {
                    val mainExecutor = remember(context) { ContextCompat.getMainExecutor(context) }
                    val barcodeScanner = remember {
                        val options = BarcodeScannerOptions.Builder()
                            .setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS)
                            .build()
                        BarcodeScanning.getClient(options)
                    }
                    val cameraController = remember(context) {
                        LifecycleCameraController(context).apply {
                            cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA
                            setEnabledUseCases(CameraController.IMAGE_ANALYSIS)
                        }
                    }

                    DisposableEffect(lifecycleOwner, cameraController, barcodeScanner) {
                        try {
                            cameraController.setImageAnalysisAnalyzer(
                                mainExecutor,
                                MlKitAnalyzer(
                                    listOf(barcodeScanner),
                                    CameraController.COORDINATE_SYSTEM_VIEW_REFERENCED,
                                    mainExecutor
                                ) { result ->
                                    val barcodes = result?.getValue(barcodeScanner)
                                    val firstCode = barcodes?.firstOrNull { !it.rawValue.isNullOrBlank() }?.rawValue
                                    if (!firstCode.isNullOrBlank()) {
                                        handleDetectedCode(firstCode)
                                    }
                                }
                            )
                            cameraController.bindToLifecycle(lifecycleOwner)
                        } catch (t: Throwable) {
                            cameraError = t.localizedMessage ?: "تعذر تشغيل الكاميرا على هذا الجهاز"
                        }
                        onDispose {
                            runCatching { cameraController.enableTorch(false) }
                            runCatching { cameraController.clearImageAnalysisAnalyzer() }
                            runCatching { cameraController.unbind() }
                            runCatching { barcodeScanner.close() }
                        }
                    }

                    LaunchedEffect(torchEnabled) {
                        runCatching { cameraController.enableTorch(torchEnabled) }
                    }

                    AndroidView(
                        factory = { ctx ->
                            PreviewView(ctx).apply {
                                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                                scaleType = PreviewView.ScaleType.FILL_CENTER
                                controller = cameraController
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )

                    ScannerViewfinderOverlay(
                        accentColor = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    // Permission denied or camera unavailable fallback
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                            modifier = Modifier.size(72.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Filled.CameraAlt,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(36.dp)
                                )
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                        Text(
                            text = if (cameraError != null) "تعذر فتح الكاميرا" else "مطلوب إذن الكاميرا",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = cameraError
                                ?: "لتمكين مسح باركود المنتجات بالكاميرا، يرجى السماح للتطبيق باستخدام الكاميرا أو إدخال الباركود يدوياً بالأسفل.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.8f),
                            textAlign = TextAlign.Center
                        )
                        if (cameraError == null) {
                            Spacer(Modifier.height(18.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(
                                    onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                ) {
                                    Text("السماح بالكاميرا")
                                }
                                if (permissionRequestedOnce) {
                                    OutlinedButton(
                                        onClick = {
                                            val intent = Intent(
                                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                Uri.fromParts("package", context.packageName, null)
                                            )
                                            context.startActivity(intent)
                                        },
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.45f)),
                                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                    ) {
                                        Text("إعدادات التطبيق")
                                    }
                                }
                            }
                        }
                    }
                }

                // Top Header Controls
                Column(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.48f))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("close_barcode_scanner_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "إغلاق الماسح",
                                tint = Color.White
                            )
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White.copy(alpha = 0.8f),
                                textAlign = TextAlign.Center
                            )
                        }

                        if (hasCameraPermission && cameraError == null) {
                            IconButton(
                                onClick = { torchEnabled = !torchEnabled },
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("toggle_torch_button")
                            ) {
                                Icon(
                                    imageVector = if (torchEnabled) Icons.Filled.FlashOn else Icons.Filled.FlashOff,
                                    contentDescription = if (torchEnabled) "إطفاء الفلاش" else "تشغيل الفلاش",
                                    tint = if (torchEnabled) Color(0xFFFFD54F) else Color.White
                                )
                            }
                        } else {
                            Spacer(Modifier.size(48.dp))
                        }
                    }

                    if (allowContinuousMode) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FilterChip(
                                selected = continuousMode,
                                onClick = { continuousMode = !continuousMode },
                                label = {
                                    Text(
                                        text = if (continuousMode) "وضع المسح المتواصل: مفعّل" else "وضع المسح المتواصل",
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = if (continuousMode) Icons.Filled.DoneAll else Icons.Filled.QrCodeScanner,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    containerColor = Color.White.copy(alpha = 0.12f),
                                    labelColor = Color.White,
                                    iconColor = Color.White,
                                    selectedContainerColor = MaterialTheme.colorScheme.primary,
                                    selectedLabelColor = Color.White,
                                    selectedLeadingIconColor = Color.White
                                ),
                                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f))
                            )
                        }
                    }
                }

                // Bottom Feedback + Manual Entry Fallback
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.62f))
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    AnimatedVisibility(visible = feedback != null) {
                        feedback?.let { fb ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (fb.success) CreditGreen.copy(alpha = 0.92f) else DebitCrimson.copy(alpha = 0.92f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = if (fb.success) Icons.Filled.CheckCircle else Icons.Filled.ErrorOutline,
                                        contentDescription = null,
                                        tint = Color.White
                                    )
                                    Text(
                                        text = fb.message,
                                        color = Color.White,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }

                    AnimatedVisibility(visible = showManualInput || !hasCameraPermission || cameraError != null) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surface,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                verticalAlignment = Alignment.Bottom,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CompactTextField(
                                    value = manualBarcode,
                                    onValueChange = { manualBarcode = it },
                                    label = "إدخال الباركود يدوياً",
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("manual_barcode_input")
                                )
                                Button(
                                    onClick = {
                                        if (manualBarcode.isNotBlank()) {
                                            lastScannedCode = ""
                                            handleDetectedCode(manualBarcode)
                                            manualBarcode = ""
                                        }
                                    },
                                    enabled = manualBarcode.isNotBlank(),
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("submit_manual_barcode_button")
                                ) {
                                    Text("تطبيق")
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (hasCameraPermission && cameraError == null) {
                            TextButton(
                                onClick = { showManualInput = !showManualInput },
                                colors = ButtonDefaults.textButtonColors(contentColor = Color.White)
                            ) {
                                Icon(Icons.Filled.Keyboard, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (showManualInput) "إخفاء الإدخال اليدوي" else "إدخال يدوي")
                            }
                        } else {
                            Spacer(Modifier.width(8.dp))
                        }

                        FilledTonalButton(
                            onClick = onDismiss,
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text(if (continuousMode) "تم / إنهاء" else "إغلاق")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ScannerViewfinderOverlay(
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    val infiniteTransition = rememberInfiniteTransition(label = "scanner_laser")
    val laserProgress by infiniteTransition.animateFloat(
        initialValue = 0.08f,
        targetValue = 0.92f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1800, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "laser_y"
    )

    Canvas(modifier = modifier) {
        val boxWidth = (size.width * 0.76f).coerceAtMost(320.dp.toPx())
        val boxHeight = (boxWidth * 0.62f).coerceAtLeast(160.dp.toPx())
        val left = (size.width - boxWidth) / 2f
        val top = (size.height - boxHeight) / 2f
        val right = left + boxWidth
        val bottom = top + boxHeight
        val radius = 18.dp.toPx()

        val cutoutPath = Path().apply {
            addRoundRect(
                RoundRect(
                    rect = Rect(left, top, right, bottom),
                    cornerRadius = CornerRadius(radius, radius)
                )
            )
        }

        clipPath(cutoutPath, clipOp = ClipOp.Difference) {
            drawRect(color = Color.Black.copy(alpha = 0.58f))
        }

        val cornerLen = 28.dp.toPx()
        val stroke = 4.dp.toPx()
        val cornerColor = Color(0xFF4ADE80)

        // Top-left corner
        drawLine(cornerColor, Offset(left, top + cornerLen), Offset(left, top), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(cornerColor, Offset(left, top), Offset(left + cornerLen, top), strokeWidth = stroke, cap = StrokeCap.Round)

        // Top-right corner
        drawLine(cornerColor, Offset(right - cornerLen, top), Offset(right, top), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(cornerColor, Offset(right, top), Offset(right, top + cornerLen), strokeWidth = stroke, cap = StrokeCap.Round)

        // Bottom-left corner
        drawLine(cornerColor, Offset(left, bottom - cornerLen), Offset(left, bottom), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(cornerColor, Offset(left, bottom), Offset(left + cornerLen, bottom), strokeWidth = stroke, cap = StrokeCap.Round)

        // Bottom-right corner
        drawLine(cornerColor, Offset(right - cornerLen, bottom), Offset(right, bottom), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(cornerColor, Offset(right, bottom), Offset(right, bottom - cornerLen), strokeWidth = stroke, cap = StrokeCap.Round)

        // Animated laser line
        val laserY = top + boxHeight * laserProgress
        drawLine(
            color = accentColor.copy(alpha = 0.9f),
            start = Offset(left + 14.dp.toPx(), laserY),
            end = Offset(right - 14.dp.toPx(), laserY),
            strokeWidth = 2.5.dp.toPx(),
            cap = StrokeCap.Round
        )
    }
}
