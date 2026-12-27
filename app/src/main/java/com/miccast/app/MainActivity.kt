package com.miccast.app

import android.Manifest
import android.content.Intent
import android.media.AudioDeviceInfo
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    private lateinit var engine: AudioRouterEngine

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        engine = AudioRouterEngine(this)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                background = Color(0xFF0F1115),
                surface = Color(0xFF181B20),
                primary = Color(0xFF4FD1C5),
                onPrimary = Color(0xFF08201E),
                secondaryContainer = Color(0xFF232830)
            )) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    MicCastScreen(engine)
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        engine.release()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MicCastScreen(engine: AudioRouterEngine) {
    val context = LocalContext.current
    val isLive by engine.isLive.collectAsState()
    val amplitude by engine.amplitude.collectAsState()
    val isClipping by engine.isClipping.collectAsState()
    val elapsedSeconds by engine.elapsedSeconds.collectAsState()
    val inputs by engine.inputs.collectAsState()
    val outputs by engine.outputs.collectAsState()
    val statusBanner by engine.statusBanner.collectAsState()

    var selectedIn by remember(inputs) { mutableStateOf(engine.selectedInput) }
    var selectedOut by remember(outputs) { mutableStateOf(engine.selectedOutput) }
    var isOutEnabled by remember { mutableStateOf(engine.outputEnabled) }

    var micGain by remember { mutableFloatStateOf(engine.micGain) }
    var speakerVol by remember { mutableFloatStateOf(engine.speakerVolume) }
    var isMuted by remember { mutableStateOf(engine.isSpeakerMuted) }

    var showConsole by remember { mutableStateOf(false) }
    var showLatencyDialog by remember { mutableStateOf(false) }
    var currentLatency by remember { mutableStateOf(engine.latencyMode) }

    var bass by remember { mutableFloatStateOf(engine.bassLevel.toFloat()) }
    var mid by remember { mutableFloatStateOf(engine.midLevel.toFloat()) }
    var treble by remember { mutableFloatStateOf(engine.trebleLevel.toFloat()) }
    var gate by remember { mutableFloatStateOf(engine.noiseGateThreshold.toFloat()) }
    var echoShield by remember { mutableStateOf(engine.echoShieldEnabled) }
    var folderLabel by remember { mutableStateOf("Music/MicCast") }

    LaunchedEffect(statusBanner) {
        if (statusBanner != null) {
            delay(4000)
            engine.dismissBanner()
        }
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        if (perms[Manifest.permission.RECORD_AUDIO] == true) {
            engine.refreshDevices(preserveOutputLock = true)
            selectedIn = engine.selectedInput
            selectedOut = engine.selectedOutput
            engine.start()
        }
    }

    val folderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
            engine.saveTreeUri = uri
            folderLabel = uri.lastPathSegment?.substringAfterLast(':') ?: "Custom Folder"
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Top Header + Delay Pill + Folder Pill + Global Reset
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "MicCast",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White
                    )
                    if (isLive) {
                        Spacer(Modifier.width(6.dp))
                        Surface(
                            shape = CircleShape,
                            color = Color(0xFFE53E3E).copy(alpha = 0.18f),
                            border = BorderStroke(1.dp, Color(0xFFE53E3E).copy(alpha = 0.5f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(5.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xFFE53E3E))
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    "REC",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFFFC8181)
                                )
                            }
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Surface(
                        shape = CircleShape,
                        color = if (currentLatency != LatencyMode.STANDARD)
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)
                        else MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier.clickable { showLatencyDialog = true }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.Speed, contentDescription = "Delay Settings", modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(4.dp))
                            Text(
                                if (currentLatency == LatencyMode.STANDARD) "Delay" else "Fast",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White
                            )
                        }
                    }

                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier.clickable { folderPicker.launch(null) }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(4.dp))
                            Text(
                                folderLabel,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 75.dp)
                            )
                        }
                    }

                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier.clickable {
                            engine.resetAll()
                            selectedIn = engine.selectedInput
                            selectedOut = engine.selectedOutput
                            isOutEnabled = engine.outputEnabled
                            micGain = engine.micGain
                            speakerVol = engine.speakerVolume
                            isMuted = engine.isSpeakerMuted
                            bass = engine.bassLevel.toFloat()
                            mid = engine.midLevel.toFloat()
                            treble = engine.trebleLevel.toFloat()
                            gate = engine.noiseGateThreshold.toFloat()
                            echoShield = engine.echoShieldEnabled
                            currentLatency = engine.latencyMode
                            folderLabel = "Music/MicCast"
                        }
                    ) {
                        Box(modifier = Modifier.padding(6.dp), contentAlignment = Alignment.Center) {
                            Icon(Icons.Rounded.RestartAlt, contentDescription = "Reset All", modifier = Modifier.size(16.dp), tint = Color.LightGray)
                        }
                    }
                }
            }

            // Section 1: Independent Routing Card
            Card(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("AUDIO ROUTING", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        SectionResetChip(onClick = {
                            engine.resetRouting()
                            selectedIn = engine.selectedInput
                            selectedOut = engine.selectedOutput
                            isOutEnabled = engine.outputEnabled
                            engine.showBanner("Routing reset to default")
                        })
                    }

                    DeviceSelectorRow(
                        label = "CAPTURE INPUT",
                        devices = inputs,
                        selected = selectedIn,
                        icon = Icons.Rounded.Mic,
                        enabled = true,
                        onSelect = {
                            selectedIn = it
                            engine.setInputDevice(it)
                        }
                    )
                    HorizontalDivider(color = Color.White.copy(alpha = 0.06f))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(modifier = Modifier.weight(1f)) {
                            DeviceSelectorRow(
                                label = if (isOutEnabled) "DELIVER TO" else "OUTPUT OFF (RECORD ONLY)",
                                devices = outputs,
                                selected = selectedOut,
                                icon = Icons.Rounded.BluetoothAudio,
                                enabled = isOutEnabled,
                                onSelect = {
                                    selectedOut = it
                                    engine.setOutputDevice(it)
                                }
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Switch(
                            checked = isOutEnabled,
                            onCheckedChange = {
                                isOutEnabled = it
                                engine.outputEnabled = it
                                engine.updateAudioParams()
                            }
                        )
                    }
                }
            }

            // Center Live Broadcast Button with Peak Clipping Ring & Live Session Timer
            val pulseScale by animateFloatAsState(if (isLive) 1f + (amplitude * 0.35f) else 1f, label = "pulse")
            val ringColor = if (isClipping) Color(0xFFED8936).copy(alpha = 0.45f) else MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.size(164.dp)) {
                    if (isLive) {
                        Box(
                            modifier = Modifier
                                .size(132.dp)
                                .scale(pulseScale)
                                .clip(CircleShape)
                                .background(ringColor)
                        )
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(122.dp)
                            .clip(CircleShape)
                            .background(if (isLive) Color(0xFFE53E3E) else MaterialTheme.colorScheme.primary)
                            .clickable {
                                if (isLive) {
                                    engine.stop()
                                } else {
                                    val req = mutableListOf(Manifest.permission.RECORD_AUDIO)
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                        req.add(Manifest.permission.BLUETOOTH_CONNECT)
                                    }
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        req.add(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                    permLauncher.launch(req.toTypedArray())
                                }
                            }
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                if (isLive) Icons.Rounded.Stop else Icons.Rounded.Mic,
                                contentDescription = null,
                                tint = if (isLive) Color.White else MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(34.dp)
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                if (isLive) "STOP" else "GO LIVE",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = if (isLive) Color.White else MaterialTheme.colorScheme.onPrimary
                            )
                        }
                    }
                }
                val mins = elapsedSeconds / 60
                val secs = elapsedSeconds % 60
                val timeStr = String.format("%02d:%02d", mins, secs)
                Text(
                    text = if (isLive) {
                        val modeLabel = if (isOutEnabled) "Live + saving" else "Recording only"
                        "$timeStr • $modeLabel -> $folderLabel"
                    } else "Tap to stream & record session",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isClipping) Color(0xFFED8936) else Color.Gray
                )
            }

            // Section 2: Gain & Speaker Levels Card
            Card(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("LEVELS & CONSOLE", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        SectionResetChip(onClick = {
                            engine.resetLevels()
                            micGain = engine.micGain
                            speakerVol = engine.speakerVolume
                            isMuted = engine.isSpeakerMuted
                            engine.showBanner("Gain & volume reset")
                        })
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.GraphicEq, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Mic Gain (${String.format("%.1f", micGain)}x)", style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(105.dp))
                        Slider(
                            value = micGain,
                            onValueChange = { micGain = it; engine.micGain = it },
                            valueRange = 0.5f..3.0f,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = { isMuted = !isMuted; engine.isSpeakerMuted = isMuted; engine.updateAudioParams() },
                            enabled = isOutEnabled,
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                if (isMuted || !isOutEnabled) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,
                                contentDescription = "Mute Speaker",
                                tint = if (isMuted || !isOutEnabled) Color(0xFFE53E3E) else MaterialTheme.colorScheme.primary
                            )
                        }
                        Spacer(Modifier.width(4.dp))
                        Text(
                            when {
                                !isOutEnabled -> "Out Off"
                                isMuted -> "Muted"
                                else -> "Speaker (${(speakerVol * 100).toInt()}%)"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.width(105.dp)
                        )
                        Slider(
                            value = speakerVol,
                            onValueChange = { speakerVol = it; engine.speakerVolume = it; engine.updateAudioParams() },
                            valueRange = 0f..1f,
                            enabled = isOutEnabled && !isMuted,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    FilledTonalButton(
                        onClick = { showConsole = true },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Audio Console (EQ & Noise Gate)")
                    }
                }
            }
        }

        // Translucent Auto-Dismissible In-App Banner Pill
        AnimatedVisibility(
            visible = statusBanner != null,
            enter = fadeIn() + slideInVertically { -it },
            exit = fadeOut() + slideOutVertically { -it },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 66.dp, start = 20.dp, end = 20.dp)
        ) {
            statusBanner?.let { msg ->
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFF1E242B).copy(alpha = 0.88f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)),
                    modifier = Modifier.clickable { engine.dismissBanner() }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(msg, style = MaterialTheme.typography.bodySmall, color = Color.White, modifier = Modifier.weight(1f))
                        Spacer(Modifier.width(8.dp))
                        Icon(Icons.Rounded.Close, contentDescription = "Dismiss", tint = Color.Gray, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }

    // Section 3: Non-Destructive Delay Fixer Pop-up Dialog (Switches Live Mid-Session)
    if (showLatencyDialog) {
        AlertDialog(
            onDismissRequest = { showLatencyDialog = false },
            containerColor = MaterialTheme.colorScheme.surface,
            title = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Audio & BT Delay", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    SectionResetChip(onClick = {
                        engine.resetDelay()
                        currentLatency = engine.latencyMode
                    })
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Bluetooth wireless codec adds ~150ms delay. Lowering buffer size cuts app delay immediately without splitting your recording:",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.LightGray
                    )
                    LatencyMode.entries.forEach { mode ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (currentLatency == mode) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f) else MaterialTheme.colorScheme.secondaryContainer,
                            border = if (currentLatency == mode) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    currentLatency = mode
                                    engine.setLatencyModeLive(mode)
                                }
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(mode.label, style = MaterialTheme.typography.labelLarge, color = Color.White)
                                Text(mode.desc, style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showLatencyDialog = false }) {
                    Text("Done", color = MaterialTheme.colorScheme.primary)
                }
            }
        )
    }

    // Section 4: Embedded Audio Console Sheet
    if (showConsole) {
        ModalBottomSheet(
            onDismissRequest = { showConsole = false },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Embedded Audio Console", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    SectionResetChip(onClick = {
                        engine.resetConsole()
                        bass = engine.bassLevel.toFloat()
                        mid = engine.midLevel.toFloat()
                        treble = engine.trebleLevel.toFloat()
                        gate = engine.noiseGateThreshold.toFloat()
                        echoShield = engine.echoShieldEnabled
                    })
                }

                Text("Bass (${(bass / 100).toInt()} dB)", style = MaterialTheme.typography.labelMedium)
                Slider(value = bass, onValueChange = { bass = it; engine.bassLevel = it.toInt().toShort(); engine.updateAudioParams() }, valueRange = -1000f..1000f)

                Text("Mid / Vocal Clarity (${(mid / 100).toInt()} dB)", style = MaterialTheme.typography.labelMedium)
                Slider(value = mid, onValueChange = { mid = it; engine.midLevel = it.toInt().toShort(); engine.updateAudioParams() }, valueRange = -1000f..1000f)

                Text("Treble (${(treble / 100).toInt()} dB)", style = MaterialTheme.typography.labelMedium)
                Slider(value = treble, onValueChange = { treble = it; engine.trebleLevel = it.toInt().toShort(); engine.updateAudioParams() }, valueRange = -1000f..1000f)

                Text("Noise Gate Threshold (${gate.toInt()})", style = MaterialTheme.typography.labelMedium)
                Slider(value = gate, onValueChange = { gate = it; engine.noiseGateThreshold = it.toInt() }, valueRange = 0f..2500f)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Feedback & Echo Shield", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = echoShield, onCheckedChange = { echoShield = it; engine.echoShieldEnabled = it })
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
fun SectionResetChip(onClick: () -> Unit) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.clickable { onClick() }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Rounded.Refresh, contentDescription = "Reset section", modifier = Modifier.size(13.dp), tint = Color.LightGray)
            Spacer(Modifier.width(4.dp))
            Text("Reset", style = MaterialTheme.typography.labelSmall, color = Color.LightGray)
        }
    }
}

@Composable
fun DeviceSelectorRow(
    label: String,
    devices: List<AudioDeviceInfo>,
    selected: AudioDeviceInfo?,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    enabled: Boolean = true,
    onSelect: (AudioDeviceInfo) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier = Modifier.alpha(if (enabled) 1f else 0.45f)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = enabled) { expanded = true }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                Text(
                    selected?.let { formatDeviceName(it) } ?: "No device detected",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(Icons.Rounded.ExpandMore, contentDescription = null, tint = Color.Gray)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            devices.forEach { dev ->
                DropdownMenuItem(
                    text = { Text(formatDeviceName(dev)) },
                    onClick = { onSelect(dev); expanded = false }
                )
            }
        }
    }
}

fun formatDeviceName(device: AudioDeviceInfo): String {
    val product = device.productName?.toString()?.takeIf { it.isNotBlank() }
    val typeLabel = when (device.type) {
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Phone Microphone"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Phone Speaker"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth Speaker"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Earphone Mic / Headset"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Wired Headphones"
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> "USB Audio"
        else -> "Audio Device"
    }
    return if (product != null && !product.equals(Build.MODEL, ignoreCase = true)) {
        "$product ($typeLabel)"
    } else {
        typeLabel
    }
}