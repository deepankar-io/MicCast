package com.miccast.app

import android.annotation.SuppressLint
import android.content.Context
import android.media.*
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.Equalizer
import android.media.audiofx.NoiseSuppressor
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class LatencyMode(val label: String, val desc: String, val bufferDivisor: Int) {
    STANDARD("Standard (Default)", "Balanced buffer, zero audio crackling", 1),
    LOW_LATENCY("Low Latency", "Smaller chunks + fast audio path (-70ms)", 2),
    ULTRA_TIGHT("Ultra Tight", "Minimum buffer size (best for strong BT/wired)", 4)
}

class AudioRouterEngine(private val context: Context) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var job: Job? = null
    private var timerJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val _isLive = MutableStateFlow(false)
    val isLive = _isLive.asStateFlow()

    private val _amplitude = MutableStateFlow(0f)
    val amplitude = _amplitude.asStateFlow()

    private val _isClipping = MutableStateFlow(false)
    val isClipping = _isClipping.asStateFlow()

    private val _elapsedSeconds = MutableStateFlow(0L)
    val elapsedSeconds = _elapsedSeconds.asStateFlow()

    private val _inputs = MutableStateFlow<List<AudioDeviceInfo>>(emptyList())
    val inputs = _inputs.asStateFlow()

    private val _outputs = MutableStateFlow<List<AudioDeviceInfo>>(emptyList())
    val outputs = _outputs.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner = _statusBanner.asStateFlow()

    var selectedInput: AudioDeviceInfo? = null
    var selectedOutput: AudioDeviceInfo? = null
    var saveTreeUri: Uri? = null

    @Volatile var outputEnabled: Boolean = true
    @Volatile var latencyMode: LatencyMode = LatencyMode.STANDARD
    @Volatile private var restartStreamRequested: Boolean = false

    @Volatile var micGain: Float = 1.2f
    @Volatile var speakerVolume: Float = 1.0f
    @Volatile var isSpeakerMuted: Boolean = false
    @Volatile var noiseGateThreshold: Int = 350
    @Volatile var echoShieldEnabled: Boolean = true

    @Volatile var bassLevel: Short = 0
    @Volatile var midLevel: Short = 200
    @Volatile var trebleLevel: Short = 150

    private var activeRecorder: AudioRecord? = null
    private var activeTrack: AudioTrack? = null
    private var equalizer: Equalizer? = null

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            refreshDevices(preserveOutputLock = true)
        }
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            refreshDevices(preserveOutputLock = true)
        }
    }

    init {
        EngineHolder.engine = this
        refreshDevices(preserveOutputLock = false)
        audioManager.registerAudioDeviceCallback(deviceCallback, null)
    }

    fun showBanner(msg: String) {
        _statusBanner.value = msg
    }

    fun dismissBanner() {
        _statusBanner.value = null
    }

    fun refreshDevices(preserveOutputLock: Boolean = true) {
        val validInputTypes = setOf(
            AudioDeviceInfo.TYPE_BUILTIN_MIC,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_HEADSET
        )
        val validOutputTypes = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_HEADSET
        )

        val inList = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .filter { it.type in validInputTypes }
            .distinctBy { "${it.type}_${it.productName}" }

        val outList = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .filter { it.type in validOutputTypes }
            .distinctBy { "${it.type}_${it.productName}" }

        _inputs.value = inList
        _outputs.value = outList

        // Auto-select wired/Type-C earphone mic if plugged in, otherwise keep current or default
        val wiredMic = inList.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }
        if (wiredMic != null) {
            selectedInput = wiredMic
            activeRecorder?.setPreferredDevice(wiredMic)
        } else if (selectedInput == null || inList.none { it.id == selectedInput?.id }) {
            selectedInput = inList.firstOrNull()
        }

        // Prevent plugging in earphones from hijacking Bluetooth speaker output
        val previousOut = selectedOutput
        if (preserveOutputLock && previousOut != null && outList.any { it.id == previousOut.id }) {
            selectedOutput = outList.first { it.id == previousOut.id }
        } else {
            selectedOutput = outList.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
                ?: outList.firstOrNull()
        }

        selectedOutput?.let { outDev ->
            activeTrack?.setPreferredDevice(outDev)
        }
        updateLiveNotification()
    }

    fun setInputDevice(device: AudioDeviceInfo) {
        selectedInput = device
        activeRecorder?.setPreferredDevice(device)
        updateLiveNotification()
    }

    fun setOutputDevice(device: AudioDeviceInfo) {
        selectedOutput = device
        audioManager.mode = AudioManager.MODE_NORMAL
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audioManager.clearCommunicationDevice()
        }
        activeTrack?.setPreferredDevice(device)
        updateLiveNotification()
    }

    fun setLatencyModeLive(mode: LatencyMode) {
        if (latencyMode != mode) {
            latencyMode = mode
            if (_isLive.value) {
                restartStreamRequested = true
            }
        }
    }

    private fun updateLiveNotification() {
        if (_isLive.value) {
            val inName = selectedInput?.let { formatDeviceName(it) } ?: "Mic"
            val outName = if (outputEnabled) {
                selectedOutput?.let { formatDeviceName(it) } ?: "Speaker"
            } else {
                "Output Off (Record Only)"
            }
            MicCastService.updateLiveText(context, "$inName -> $outName")
        }
    }

    fun resetRouting() {
        selectedInput = null
        selectedOutput = null
        outputEnabled = true
        refreshDevices(preserveOutputLock = false)
        selectedInput?.let { activeRecorder?.setPreferredDevice(it) }
        selectedOutput?.let { activeTrack?.setPreferredDevice(it) }
        updateAudioParams()
        updateLiveNotification()
    }

    fun resetLevels() {
        micGain = 1.2f
        speakerVolume = 1.0f
        isSpeakerMuted = false
        updateAudioParams()
    }

    fun resetConsole() {
        bassLevel = 0
        midLevel = 200
        trebleLevel = 150
        noiseGateThreshold = 350
        echoShieldEnabled = true
        updateAudioParams()
    }

    fun resetDelay() {
        setLatencyModeLive(LatencyMode.STANDARD)
    }

    fun resetAll() {
        saveTreeUri = null
        resetRouting()
        resetLevels()
        resetConsole()
        resetDelay()
        showBanner("All settings reset to default")
    }

    fun updateAudioParams() {
        val shouldPlay = outputEnabled && !isSpeakerMuted
        activeTrack?.setVolume(if (shouldPlay) speakerVolume else 0f)
        equalizer?.let { eq ->
            val bands = eq.numberOfBands
            if (bands >= 3) {
                eq.setBandLevel(0, bassLevel)
                eq.setBandLevel((bands / 2).toShort(), midLevel)
                eq.setBandLevel((bands - 1).toShort(), trebleLevel)
            }
        }
        updateLiveNotification()
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (_isLive.value) return
        _isLive.value = true
        _elapsedSeconds.value = 0L

        audioManager.mode = AudioManager.MODE_NORMAL
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audioManager.clearCommunicationDevice()
        }

        val inName = selectedInput?.let { formatDeviceName(it) } ?: "Mic"
        val outName = if (outputEnabled) {
            selectedOutput?.let { formatDeviceName(it) } ?: "Speaker"
        } else "Output Off (Record Only)"
        MicCastService.startLive(context, "$inName -> $outName")

        timerJob = scope.launch {
            while (isActive && _isLive.value) {
                delay(1000)
                if (_isLive.value) {
                    _elapsedSeconds.value += 1L
                }
            }
        }

        job = scope.launch {
            val sampleRate = 44100
            val channelIn = AudioFormat.CHANNEL_IN_MONO
            val channelOut = AudioFormat.CHANNEL_OUT_MONO
            val encoding = AudioFormat.ENCODING_PCM_16BIT

            val tempFile = File(context.cacheDir, "session_temp.wav")
            val fileOut = FileOutputStream(tempFile)
            writeWavHeader(fileOut, sampleRate, 1, 16)
            var totalAudioBytes = 0L

            try {
                while (isActive && _isLive.value) {
                    restartStreamRequested = false

                    val minBufIn = AudioRecord.getMinBufferSize(sampleRate, channelIn, encoding)
                    val minBufOut = AudioTrack.getMinBufferSize(sampleRate, channelOut, encoding)
                    val baseBuffer = max(minBufIn, minBufOut).coerceAtLeast(2048)

                    val bufferSize = if (latencyMode == LatencyMode.STANDARD) {
                        baseBuffer
                    } else {
                        (baseBuffer / latencyMode.bufferDivisor).coerceAtLeast(512)
                    }

                    val recorder = AudioRecord.Builder()
                        .setAudioSource(MediaRecorder.AudioSource.MIC)
                        .setAudioFormat(
                            AudioFormat.Builder()
                                .setEncoding(encoding)
                                .setSampleRate(sampleRate)
                                .setChannelMask(channelIn)
                                .build()
                        )
                        .setBufferSizeInBytes(bufferSize)
                        .build()

                    selectedInput?.let { recorder.setPreferredDevice(it) }
                    activeRecorder = recorder

                    val aec = if (echoShieldEnabled && AcousticEchoCanceler.isAvailable()) {
                        AcousticEchoCanceler.create(recorder.audioSessionId)?.apply { enabled = true }
                    } else null

                    val ns = if (NoiseSuppressor.isAvailable()) {
                        NoiseSuppressor.create(recorder.audioSessionId)?.apply { enabled = true }
                    } else null

                    val trackBuilder = AudioTrack.Builder()
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                .build()
                        )
                        .setAudioFormat(
                            AudioFormat.Builder()
                                .setEncoding(encoding)
                                .setSampleRate(sampleRate)
                                .setChannelMask(channelOut)
                                .build()
                        )
                        .setBufferSizeInBytes(bufferSize)
                        .setTransferMode(AudioTrack.MODE_STREAM)

                    if (latencyMode != LatencyMode.STANDARD) {
                        trackBuilder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                    }

                    val track = trackBuilder.build()
                    selectedOutput?.let { track.setPreferredDevice(it) }
                    activeTrack = track

                    equalizer = try {
                        Equalizer(0, track.audioSessionId).apply { enabled = true }
                    } catch (_: Exception) { null }

                    updateAudioParams()

                    val shortBuffer = ShortArray(bufferSize / 2)
                    val byteBuffer = ByteArray(bufferSize)

                    try {
                        recorder.startRecording()
                        track.play()

                        while (isActive && _isLive.value && !restartStreamRequested) {
                            val readCount = recorder.read(shortBuffer, 0, shortBuffer.size)
                            if (readCount > 0) {
                                var peak = 0
                                for (i in 0 until readCount) {
                                    var sample = shortBuffer[i].toInt()
                                    if (abs(sample) < noiseGateThreshold) {
                                        sample = 0
                                    } else {
                                        sample = (sample * micGain).toInt()
                                        sample = max(-32768, min(32767, sample))
                                    }
                                    shortBuffer[i] = sample.toShort()
                                    if (abs(sample) > peak) peak = abs(sample)
                                }
                                _amplitude.value = (peak / 32768f).coerceIn(0f, 1f)
                                _isClipping.value = peak >= 32000

                                ByteBuffer.wrap(byteBuffer).order(ByteOrder.LITTLE_ENDIAN)
                                    .asShortBuffer().put(shortBuffer, 0, readCount)
                                val bytesCount = readCount * 2

                                if (outputEnabled) {
                                    track.write(byteBuffer, 0, bytesCount)
                                }

                                fileOut.write(byteBuffer, 0, bytesCount)
                                totalAudioBytes += bytesCount
                            }
                        }
                    } finally {
                        try { recorder.stop(); recorder.release() } catch (_: Exception) {}
                        try { track.stop(); track.release() } catch (_: Exception) {}
                        aec?.release()
                        ns?.release()
                        equalizer?.release()
                        activeRecorder = null
                        activeTrack = null
                        equalizer = null
                    }
                }
            } finally {
                _amplitude.value = 0f
                _isClipping.value = false
                MicCastService.stopLive(context)

                fileOut.flush()
                fileOut.close()
                finalizeWavHeader(tempFile, totalAudioBytes)
                exportRecording(tempFile)
            }
        }
    }

    fun stop() {
        _isLive.value = false
        timerJob?.cancel()
        job?.cancel()
        MicCastService.stopLive(context)
    }

    private fun exportRecording(tempFile: File) {
        if (!tempFile.exists() || tempFile.length() <= 44) return
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "MicCast_$timestamp.wav"

        try {
            val treeUri = saveTreeUri
            if (treeUri != null) {
                val dir = DocumentFile.fromTreeUri(context, treeUri)
                val docFile = dir?.createFile("audio/wav", fileName)
                if (docFile != null) {
                    context.contentResolver.openOutputStream(docFile.uri)?.use { out ->
                        tempFile.inputStream().use { it.copyTo(out) }
                    }
                    tempFile.delete()
                    val folderName = treeUri.lastPathSegment?.substringAfterLast(':') ?: "Selected Folder"
                    showBanner("Saved $fileName to $folderName")
                    MicCastService.showSavedNotification(context, fileName, folderName, treeUri)
                    return
                }
            }
            val defaultDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
                "MicCast"
            ).apply { mkdirs() }
            tempFile.copyTo(File(defaultDir, fileName), overwrite = true)
            tempFile.delete()
            showBanner("Saved $fileName to Music/MicCast")
            MicCastService.showSavedNotification(context, fileName, "Music/MicCast", null)
        } catch (e: Exception) {
            showBanner("Save failed: ${e.localizedMessage ?: "Storage error"}")
        }
    }

    private fun writeWavHeader(out: OutputStream, sampleRate: Int, channels: Int, bitsPerSample: Int) {
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray())
        header.putInt(0)
        header.put("WAVE".toByteArray())
        header.put("fmt ".toByteArray())
        header.putInt(16)
        header.putShort(1)
        header.putShort(channels.toShort())
        header.putInt(sampleRate)
        header.putInt(byteRate)
        header.putShort((channels * bitsPerSample / 8).toShort())
        header.putShort(bitsPerSample.toShort())
        header.put("data".toByteArray())
        header.putInt(0)
        out.write(header.array())
    }

    private fun finalizeWavHeader(file: File, totalAudioLen: Long) {
        try {
            RandomAccessFile(file, "rw").use { raf ->
                raf.seek(4)
                raf.write(intToLittleEndian((totalAudioLen + 36).toInt()))
                raf.seek(40)
                raf.write(intToLittleEndian(totalAudioLen.toInt()))
            }
        } catch (_: Exception) {}
    }

    private fun intToLittleEndian(value: Int): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()

    fun release() {
        stop()
        audioManager.unregisterAudioDeviceCallback(deviceCallback)
        if (EngineHolder.engine === this) {
            EngineHolder.engine = null
        }
    }
}