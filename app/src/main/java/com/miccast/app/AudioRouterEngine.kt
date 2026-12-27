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

class AudioRouterEngine(private val context: Context) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var job: Job? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val _isLive = MutableStateFlow(false)
    val isLive = _isLive.asStateFlow()

    private val _amplitude = MutableStateFlow(0f)
    val amplitude = _amplitude.asStateFlow()

    private val _inputs = MutableStateFlow<List<AudioDeviceInfo>>(emptyList())
    val inputs = _inputs.asStateFlow()

    private val _outputs = MutableStateFlow<List<AudioDeviceInfo>>(emptyList())
    val outputs = _outputs.asStateFlow()

    private val _saveNotification = MutableStateFlow<String?>(null)
    val saveNotification = _saveNotification.asStateFlow()

    var selectedInput: AudioDeviceInfo? = null
    var selectedOutput: AudioDeviceInfo? = null
    var saveTreeUri: Uri? = null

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
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = refreshDevices()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = refreshDevices()
    }

    init {
        refreshDevices()
        audioManager.registerAudioDeviceCallback(deviceCallback, null)
    }

    fun dismissNotification() {
        _saveNotification.value = null
    }

    fun refreshDevices() {
        val validInputTypes = setOf(
            AudioDeviceInfo.TYPE_BUILTIN_MIC,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        )
        // Use A2DP (Media) for Bluetooth speakers so audio routes reliably without call-mode lockout
        val validOutputTypes = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE
        )

        val inList = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .filter { it.type in validInputTypes }
            .distinctBy { formatDeviceName(it) }

        val outList = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .filter { it.type in validOutputTypes }
            .distinctBy { formatDeviceName(it) }

        _inputs.value = inList
        _outputs.value = outList

        if (selectedInput == null || inList.none { it.id == selectedInput?.id }) {
            selectedInput = inList.firstOrNull()
        }
        if (selectedOutput == null || outList.none { it.id == selectedOutput?.id }) {
            selectedOutput = outList.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
                ?: outList.firstOrNull()
        }
    }

    fun setInputDevice(device: AudioDeviceInfo) {
        selectedInput = device
        activeRecorder?.setPreferredDevice(device)
    }

    fun setOutputDevice(device: AudioDeviceInfo) {
        selectedOutput = device
        activeTrack?.setPreferredDevice(device)
    }

    fun updateAudioParams() {
        activeTrack?.setVolume(if (isSpeakerMuted) 0f else speakerVolume)
        equalizer?.let { eq ->
            val bands = eq.numberOfBands
            if (bands >= 3) {
                eq.setBandLevel(0, bassLevel)
                eq.setBandLevel((bands / 2).toShort(), midLevel)
                eq.setBandLevel((bands - 1).toShort(), trebleLevel)
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (_isLive.value) return
        _isLive.value = true

        // Ensure normal media routing mode (not call mode) so Bluetooth A2DP works
        audioManager.mode = AudioManager.MODE_NORMAL
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audioManager.clearCommunicationDevice()
        }

        job = scope.launch {
            val sampleRate = 44100
            val channelIn = AudioFormat.CHANNEL_IN_MONO
            val channelOut = AudioFormat.CHANNEL_OUT_MONO
            val encoding = AudioFormat.ENCODING_PCM_16BIT

            val minBufIn = AudioRecord.getMinBufferSize(sampleRate, channelIn, encoding)
            val minBufOut = AudioTrack.getMinBufferSize(sampleRate, channelOut, encoding)
            val bufferSize = max(minBufIn, minBufOut).coerceAtLeast(2048)

            // Use MIC source so Android does not force call-mode routing to earpiece/internal speaker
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

            val track = AudioTrack.Builder()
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
                .build()

            selectedOutput?.let { track.setPreferredDevice(it) }
            activeTrack = track

            equalizer = try {
                Equalizer(0, track.audioSessionId).apply { enabled = true }
            } catch (_: Exception) { null }

            updateAudioParams()

            val tempFile = File(context.cacheDir, "session_temp.wav")
            val fileOut = FileOutputStream(tempFile)
            writeWavHeader(fileOut, sampleRate, 1, 16)
            var totalAudioBytes = 0L

            val shortBuffer = ShortArray(bufferSize / 2)
            val byteBuffer = ByteArray(bufferSize)

            try {
                recorder.startRecording()
                track.play()

                while (isActive && _isLive.value) {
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

                        ByteBuffer.wrap(byteBuffer).order(ByteOrder.LITTLE_ENDIAN)
                            .asShortBuffer().put(shortBuffer, 0, readCount)
                        val bytesCount = readCount * 2

                        track.write(byteBuffer, 0, bytesCount)
                        fileOut.write(byteBuffer, 0, bytesCount)
                        totalAudioBytes += bytesCount
                    }
                }
            } finally {
                _amplitude.value = 0f
                try { recorder.stop(); recorder.release() } catch (_: Exception) {}
                try { track.stop(); track.release() } catch (_: Exception) {}
                aec?.release()
                ns?.release()
                equalizer?.release()
                activeRecorder = null
                activeTrack = null
                equalizer = null

                fileOut.flush()
                fileOut.close()
                finalizeWavHeader(tempFile, totalAudioBytes)
                exportRecording(tempFile)
            }
        }
    }

    fun stop() {
        _isLive.value = false
        job?.cancel()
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
                    _saveNotification.value = "Saved $fileName to $folderName"
                    return
                }
            }
            val defaultDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
                "MicCast"
            ).apply { mkdirs() }
            tempFile.copyTo(File(defaultDir, fileName), overwrite = true)
            tempFile.delete()
            _saveNotification.value = "Saved $fileName to Music/MicCast"
        } catch (e: Exception) {
            _saveNotification.value = "Save failed: ${e.localizedMessage ?: "Storage error"}"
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
    }
}