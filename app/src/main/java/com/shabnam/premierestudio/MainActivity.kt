package com.shabnam.premierestudio

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.media.MediaMetadataRetriever
import android.media.MediaExtractor
import android.media.MediaCodec
import java.nio.ByteOrder
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Toast
import android.widget.ImageView
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.Contrast
import androidx.media3.effect.HslAdjustment
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Composition
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.media3.ui.PlayerView
import androidx.media3.ui.AspectRatioFrameLayout
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal data class TimelineVideoClip(
    val id: String = UUID.randomUUID().toString(),
    val uri: Uri,
    val startMs: Long,
    val endMs: Long
)

/** Returns two independent source ranges, or null when the cut is outside the clip. */
internal fun splitTimelineVideoClip(clip: TimelineVideoClip, cutPositionMs: Long): Pair<TimelineVideoClip, TimelineVideoClip>? {
    if (clip.startMs < 0L || clip.endMs <= clip.startMs ||
        cutPositionMs <= clip.startMs || cutPositionMs >= clip.endMs) return null
    return clip.copy(endMs = cutPositionMs) to
        clip.copy(id = UUID.randomUUID().toString(), startMs = cutPositionMs)
}

/** Finds the next timeline item in edit order; returns null at the end or for an unknown ID. */
internal fun nextTimelineVideoClip(clips: List<TimelineVideoClip>, currentId: String): TimelineVideoClip? {
    val currentIndex = clips.indexOfFirst { it.id == currentId }
    return if (currentIndex >= 0) clips.getOrNull(currentIndex + 1) else null
}

/** Decode an audio URI to compact PCM amplitude buckets for an editable timeline waveform. */
private fun decodeAudioWaveform(context: android.content.Context, uri: Uri, bucketCount: Int = 120): List<Float> {
    val extractor = MediaExtractor()
    var codec: MediaCodec? = null
    try {
        extractor.setDataSource(context, uri, null)
        var audioTrack = -1
        var audioMime: String? = null
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(android.media.MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) { audioTrack = i; audioMime = mime; break }
        }
        if (audioTrack < 0 || audioMime == null) return emptyList()
        extractor.selectTrack(audioTrack)
        codec = MediaCodec.createDecoderByType(audioMime)
        codec.configure(extractor.getTrackFormat(audioTrack), null, null, 0)
        codec.start()
        val info = MediaCodec.BufferInfo()
        val windows = ArrayList<Float>()
        var windowPeak = 0f
        var samplesInWindow = 0
        var inputDone = false
        var outputDone = false
        var guard = 0
        while (!outputDone && guard++ < 200000) {
            if (!inputDone) {
                val inputIndex = codec.dequeueInputBuffer(10000)
                if (inputIndex >= 0) {
                    val inputBuffer = codec.getInputBuffer(inputIndex) ?: continue
                    val size = extractor.readSampleData(inputBuffer, 0)
                    if (size < 0) {
                        codec.queueInputBuffer(inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(inputIndex, 0, size, extractor.sampleTime.coerceAtLeast(0L), 0)
                        extractor.advance()
                    }
                }
            }
            when (val outputIndex = codec.dequeueOutputBuffer(info, 10000)) {
                MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> Unit
                else -> if (outputIndex >= 0) {
                    val output = codec.getOutputBuffer(outputIndex)
                    if (output != null && info.size > 0) {
                        output.position(info.offset)
                        output.limit(info.offset + info.size)
                        val pcm = output.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        while (pcm.hasRemaining()) {
                            val amplitude = kotlin.math.abs(pcm.get().toInt()).toFloat() / 32768f
                            if (amplitude > windowPeak) windowPeak = amplitude
                            samplesInWindow++
                            if (samplesInWindow >= 2048) {
                                windows.add(windowPeak)
                                windowPeak = 0f
                                samplesInWindow = 0
                            }
                        }
                    }
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    codec.releaseOutputBuffer(outputIndex, false)
                }
            }
        }
        if (samplesInWindow > 0) windows.add(windowPeak)
        if (windows.isEmpty()) return emptyList()
        return List(bucketCount) { index ->
            val from = (index * windows.size / bucketCount).coerceAtMost(windows.lastIndex)
            val to = (((index + 1) * windows.size / bucketCount).coerceAtLeast(from + 1)).coerceAtMost(windows.size)
            (from until to).maxOfOrNull { windows[it] }?.coerceIn(0.04f, 1f) ?: 0.04f
        }
    } catch (_: Exception) {
        return emptyList()
    } finally {
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        runCatching { extractor.release() }
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xFF20B8AE),
                secondary = Color(0xFF55C8C0),
                background = Color(0xFF17191C),
                surface = Color(0xFF24272B)
            )) { EditorHome() }
        }
    }
}

@Composable
private fun EditorHome() {
    val context = LocalContext.current
    val videoUris = remember { mutableStateListOf<Uri>() }
    val videoSegments = remember { mutableStateListOf<TimelineVideoClip>() }
    var selectedSegmentId by remember { mutableStateOf<String?>(null) }
    var autoPlayAfterClipSwitch by remember { mutableStateOf(false) }
    val audioUris = remember { mutableStateListOf<Uri>() }
    val audioTrackVolumes = remember { mutableStateMapOf<String, Float>() }
    var selectedAudio by remember { mutableStateOf<Uri?>(null) }
    var audioWaveform by remember { mutableStateOf<List<Float>>(emptyList()) }
    val imageUris = remember { mutableStateListOf<Uri>() }
    var selectedImage by remember { mutableStateOf<Uri?>(null) }
    var stickerSizeDp by remember { mutableFloatStateOf(88f) }
    var stickerPositionIndex by remember { mutableIntStateOf(8) }
    val stickerAlignments = listOf(Alignment.TopStart, Alignment.TopCenter, Alignment.TopEnd, Alignment.CenterStart, Alignment.Center, Alignment.CenterEnd, Alignment.BottomStart, Alignment.BottomCenter, Alignment.BottomEnd)
    var selectedVideo by remember { mutableStateOf<Uri?>(null) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var timelineZoom by remember { mutableFloatStateOf(1f) }
    var slipCutMode by remember { mutableStateOf(false) }
    var slipCutStartMs by remember { mutableStateOf<Long?>(null) }
    var slipCutStartClipId by remember { mutableStateOf<String?>(null) }
    val cutClipIds = remember { mutableStateListOf<String>() }
    val lockedClipIds = remember { mutableStateListOf<String>() }
    val clipKeyframes = remember { mutableStateMapOf<String, List<Long>>() }
    val clipCurves = remember { mutableStateMapOf<String, String>() }
    var replaceTargetClipId by remember { mutableStateOf<String?>(null) }
    var showTrimDialog by remember { mutableStateOf(false) }
    var pendingRemoveClipId by remember { mutableStateOf<String?>(null) }
    var trimStart by remember { mutableLongStateOf(0L) }
    var trimEnd by remember { mutableLongStateOf(0L) }
    var exporting by remember { mutableStateOf(false) }
    var exportHeight by remember { mutableIntStateOf(1080) }
    var qualityEnhanceEnabled by remember { mutableStateOf(false) }
    var qualityEnhanceStrength by remember { mutableFloatStateOf(0.5f) }
    var aiUpscaleBusy by remember { mutableStateOf(false) }
    var aiUpscaleStatus by remember { mutableStateOf("Offline Real-ESRGAN image model ready") }
    var aiVideoBusy by remember { mutableStateOf(false) }
    var aiVideoProgress by remember { mutableFloatStateOf(0f) }
    var aiVideoStatus by remember { mutableStateOf("Select a video to run offline AI frame enhancement") }
    var showAdvancedControls by remember { mutableStateOf(false) }
    var selectedToolTab by remember { mutableStateOf("Edit") }
    var filterPreset by remember { mutableStateOf("Original") }
    var showKitsDialog by remember { mutableStateOf(false) }
    val editorScope = rememberCoroutineScope()
    var playbackSpeed by remember { mutableFloatStateOf(1f) }
    var previewResizeMode by remember { mutableIntStateOf(AspectRatioFrameLayout.RESIZE_MODE_FIT) }
    var previewVolume by remember { mutableFloatStateOf(1f) }
    var previewMuted by remember { mutableStateOf(false) }
    var backgroundAudioVolume by remember { mutableFloatStateOf(0.7f) }
    var audioPreviewLooping by remember { mutableStateOf(true) }
    var titleText by remember { mutableStateOf("") }
    var titleSizeSp by remember { mutableFloatStateOf(32f) }
    var titleColorIndex by remember { mutableIntStateOf(0) }
    var titleBackgroundEnabled by remember { mutableStateOf(true) }
    var titleStyleIndex by remember { mutableIntStateOf(0) }
    var titleOpacity by remember { mutableFloatStateOf(1f) }
    var titlePositionIndex by remember { mutableIntStateOf(7) }
    val titleAlignments = listOf(Alignment.TopStart, Alignment.TopCenter, Alignment.TopEnd, Alignment.CenterStart, Alignment.Center, Alignment.CenterEnd, Alignment.BottomStart, Alignment.BottomCenter, Alignment.BottomEnd)
    val titleStyles = listOf("Bold", "Normal", "Italic")
    val titleColors = listOf(android.graphics.Color.WHITE, android.graphics.Color.YELLOW, android.graphics.Color.CYAN, android.graphics.Color.RED, android.graphics.Color.GREEN)
    var lastDeletedVideo by remember { mutableStateOf<Pair<Int, TimelineVideoClip>?>(null) }
    var exportMessage by remember { mutableStateOf("Select a video clip to edit") }

    fun loadSegmentDuration(clip: TimelineVideoClip) {
        editorScope.launch {
            val mediaDuration = withContext(Dispatchers.IO) {
                val retriever = MediaMetadataRetriever()
                try {
                    runCatching {
                        retriever.setDataSource(context, clip.uri)
                        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    }.getOrDefault(0L)
                } finally {
                    runCatching { retriever.release() }
                }
            }
            if (mediaDuration > clip.startMs) {
                val index = videoSegments.indexOfFirst { it.id == clip.id }
                if (index >= 0 && videoSegments[index].endMs <= videoSegments[index].startMs) {
                    videoSegments[index] = videoSegments[index].copy(endMs = mediaDuration)
                    if (selectedSegmentId == clip.id) {
                        durationMs = mediaDuration
                        trimStart = clip.startMs
                        trimEnd = mediaDuration
                    }
                }
            }
        }
    }

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        uris.forEach { uri ->
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: SecurityException) { }
            when (context.contentResolver.getType(uri)?.substringBefore('/') ?: "") {
                "video" -> {
                    val replaceId = replaceTargetClipId
                    if (replaceId != null) {
                        val index = videoSegments.indexOfFirst { it.id == replaceId }
                        if (index >= 0) {
                            val oldClip = videoSegments[index]
                            val replacementClip = TimelineVideoClip(id = oldClip.id, uri = uri, startMs = 0L, endMs = 0L)
                            videoSegments[index] = replacementClip
                            if (uri !in videoUris) videoUris.add(uri)
                            selectedVideo = uri
                            selectedSegmentId = replacementClip.id
                            trimStart = replacementClip.startMs
                            trimEnd = replacementClip.endMs
                            loadSegmentDuration(replacementClip)
                            Toast.makeText(context, "Selected clip replace ho gaya", Toast.LENGTH_SHORT).show()
                        }
                        replaceTargetClipId = null
                    } else if (uri !in videoUris) {
                        videoUris.add(uri)
                        val clip = TimelineVideoClip(uri = uri, startMs = 0L, endMs = 0L)
                        videoSegments.add(clip)
                        if (selectedVideo == null) {
                            selectedVideo = uri
                            selectedSegmentId = clip.id
                        }
                        loadSegmentDuration(clip)
                    }
                }
                "audio" -> if (uri !in audioUris) {
                    audioUris.add(uri)
                    audioTrackVolumes[uri.toString()] = 1f
                    if (selectedAudio == null) selectedAudio = uri
                }
                "image" -> if (uri !in imageUris) {
                    imageUris.add(uri)
                    if (selectedImage == null) selectedImage = uri
                }
            }
        }
    }

    LaunchedEffect(selectedAudio) {
        val uri = selectedAudio
        audioWaveform = emptyList()
        if (uri != null) {
            audioWaveform = withContext(Dispatchers.IO) { decodeAudioWaveform(context, uri) }
        }
    }

    val saveProjectLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { projectUri ->
        projectUri?.let { target ->
            try {
                val project = JSONObject().apply {
                    put("format", "shabnam-premiere-project")
                    put("version", 2)
                    put("videos", JSONArray().apply { videoUris.forEach { put(it.toString()) } })
                    put("videoSegments", JSONArray().apply {
                        videoSegments.forEach { clip ->
                            put(JSONObject().apply {
                                put("id", clip.id)
                                put("uri", clip.uri.toString())
                                put("startMs", clip.startMs)
                                put("endMs", clip.endMs)
                            })
                        }
                    })
                    put("selectedSegmentId", selectedSegmentId ?: JSONObject.NULL)
                    put("lockedClipIds", JSONArray().apply { lockedClipIds.forEach { put(it) } })
                    put("clipKeyframes", JSONObject().apply {
                        clipKeyframes.forEach { (id, frames) -> put(id, JSONArray().apply { frames.forEach { put(it) } }) }
                    })
                    put("clipCurves", JSONObject().apply { clipCurves.forEach { (id, curve) -> put(id, curve) } })
                    put("audios", JSONArray().apply { audioUris.forEach { put(it.toString()) } })
                    put("audioTrackVolumes", JSONObject().apply { audioUris.forEach { uri -> put(uri.toString(), audioTrackVolumes[uri.toString()] ?: 1.0f) } })
                    put("images", JSONArray().apply { imageUris.forEach { put(it.toString()) } })
                    put("selectedVideo", selectedVideo?.toString() ?: JSONObject.NULL)
                    put("selectedAudio", selectedAudio?.toString() ?: JSONObject.NULL)
                    put("selectedImage", selectedImage?.toString() ?: JSONObject.NULL)
                    put("titleText", titleText)
                    put("titleSizeSp", titleSizeSp.toDouble())
                    put("titleColorIndex", titleColorIndex)
                    put("titleBackgroundEnabled", titleBackgroundEnabled)
                    put("titleStyleIndex", titleStyleIndex)
                    put("titleOpacity", titleOpacity.toDouble())
                    put("titlePositionIndex", titlePositionIndex)
                    put("stickerSizeDp", stickerSizeDp.toDouble())
                    put("stickerPositionIndex", stickerPositionIndex)
                    put("trimStart", trimStart)
                    put("trimEnd", trimEnd)
                    put("exportHeight", exportHeight)
                    put("qualityEnhanceEnabled", qualityEnhanceEnabled)
                    put("qualityEnhanceStrength", qualityEnhanceStrength.toDouble())
                    put("filterPreset", filterPreset)
                    put("playbackSpeed", playbackSpeed.toDouble())
                    put("previewResizeMode", previewResizeMode)
                    put("previewVolume", previewVolume.toDouble())
                    put("previewMuted", previewMuted)
                    put("backgroundAudioVolume", backgroundAudioVolume.toDouble())
                    put("audioPreviewLooping", audioPreviewLooping)
                }
                context.contentResolver.openOutputStream(target)?.bufferedWriter()?.use { it.write(project.toString(2)) }
                    ?: throw IllegalStateException("Project file save nahi hua")
                Toast.makeText(context, "Project save ho gaya", Toast.LENGTH_LONG).show()
            } catch (error: Exception) {
                Toast.makeText(context, "Project save failed: ${error.message}", Toast.LENGTH_LONG).show()
            }
        }
    }
    val openProjectLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { projectUri ->
        projectUri?.let { source ->
            try {
                context.contentResolver.takePersistableUriPermission(
                    source, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
                val raw = context.contentResolver.openInputStream(source)?.bufferedReader()?.use { it.readText() }
                    ?: throw IllegalStateException("Project file read nahi hua")
                val project = JSONObject(raw)
                require(project.optString("format") == "shabnam-premiere-project") { "Invalid Shabnam project" }
                fun readUris(key: String): List<Uri> {
                    val array = project.optJSONArray(key) ?: JSONArray()
                    return (0 until array.length()).mapNotNull { index ->
                        runCatching { Uri.parse(array.getString(index)) }.getOrNull()
                    }
                }
                videoUris.clear(); videoUris.addAll(readUris("videos"))
                videoSegments.clear()
                val savedSegments = project.optJSONArray("videoSegments")
                if (savedSegments != null) {
                    for (index in 0 until savedSegments.length()) {
                        val item = savedSegments.optJSONObject(index) ?: continue
                        val clipUri = runCatching { Uri.parse(item.getString("uri")) }.getOrNull() ?: continue
                        if (clipUri !in videoUris) continue
                        videoSegments.add(TimelineVideoClip(
                            id = item.optString("id").ifBlank { UUID.randomUUID().toString() },
                            uri = clipUri,
                            startMs = item.optLong("startMs", 0L).coerceAtLeast(0L),
                            endMs = item.optLong("endMs", 0L).coerceAtLeast(0L)
                        ))
                    }
                } else {
                    videoUris.forEach { clipUri ->
                        videoSegments.add(TimelineVideoClip(uri = clipUri, startMs = 0L, endMs = 0L))
                    }
                }
                selectedSegmentId = project.optString("selectedSegmentId")
                    .takeIf { candidate -> candidate.isNotBlank() && candidate != "null" && videoSegments.any { it.id == candidate } }
                    ?: videoSegments.firstOrNull()?.id
                lockedClipIds.clear()
                val savedLocks = project.optJSONArray("lockedClipIds") ?: JSONArray()
                for (i in 0 until savedLocks.length()) savedLocks.optString(i).takeIf { id -> videoSegments.any { it.id == id } }?.let { lockedClipIds.add(it) }
                clipKeyframes.clear()
                val savedKeyframes = project.optJSONObject("clipKeyframes")
                if (savedKeyframes != null) {
                    val keys = savedKeyframes.keys()
                    while (keys.hasNext()) {
                        val id = keys.next()
                        val frames = savedKeyframes.optJSONArray(id) ?: continue
                        if (videoSegments.any { it.id == id }) clipKeyframes[id] = (0 until frames.length()).map { frames.optLong(it) }
                    }
                }
                clipCurves.clear()
                val savedCurves = project.optJSONObject("clipCurves")
                if (savedCurves != null) {
                    val keys = savedCurves.keys()
                    while (keys.hasNext()) {
                        val id = keys.next()
                        if (videoSegments.any { it.id == id }) clipCurves[id] = savedCurves.optString(id, "Linear")
                    }
                }
                audioUris.clear(); audioUris.addAll(readUris("audios"))
                audioTrackVolumes.clear()
                val savedTrackVolumes = project.optJSONObject("audioTrackVolumes")
                audioUris.forEach { uri -> audioTrackVolumes[uri.toString()] = savedTrackVolumes?.optDouble(uri.toString(), 1.0)?.toFloat()?.coerceIn(0f, 1f) ?: 1f }
                imageUris.clear(); imageUris.addAll(readUris("images"))
                val requestedVideo = project.optString("selectedVideo").takeIf { it.isNotBlank() && it != "null" }?.let(Uri::parse)
                selectedVideo = videoSegments.firstOrNull { it.id == selectedSegmentId }?.uri
                    ?: requestedVideo?.takeIf { it in videoUris } ?: videoSegments.firstOrNull()?.uri
                videoSegments.filter { it.endMs <= it.startMs }.forEach { loadSegmentDuration(it) }
                selectedAudio = project.optString("selectedAudio").takeIf { it.isNotBlank() && it != "null" }?.let(Uri::parse)
                    ?.takeIf { it in audioUris } ?: audioUris.firstOrNull()
                selectedImage = project.optString("selectedImage").takeIf { it.isNotBlank() && it != "null" }?.let(Uri::parse)
                    ?.takeIf { it in imageUris }
                titleText = project.optString("titleText", "")
                titleSizeSp = project.optDouble("titleSizeSp", 32.0).toFloat().coerceIn(18f, 56f)
                titleColorIndex = project.optInt("titleColorIndex", 0).coerceIn(0, 4)
                titleBackgroundEnabled = project.optBoolean("titleBackgroundEnabled", true)
                titleStyleIndex = project.optInt("titleStyleIndex", 0).coerceIn(0, 2)
                titleOpacity = project.optDouble("titleOpacity", 1.0).toFloat().coerceIn(0.2f, 1f)
                titlePositionIndex = project.optInt("titlePositionIndex", 7).coerceIn(0, 8)
                stickerSizeDp = project.optDouble("stickerSizeDp", 88.0).toFloat().coerceIn(48f, 180f)
                stickerPositionIndex = project.optInt("stickerPositionIndex", 8).coerceIn(0, 8)
                trimStart = project.optLong("trimStart", 0L).coerceAtLeast(0L)
                trimEnd = project.optLong("trimEnd", 0L).coerceAtLeast(0L)
                exportHeight = project.optInt("exportHeight", 1080).takeIf { it in listOf(480, 720, 1080) } ?: 1080
                qualityEnhanceEnabled = project.optBoolean("qualityEnhanceEnabled", false)
                qualityEnhanceStrength = project.optDouble("qualityEnhanceStrength", 0.5).toFloat().coerceIn(0f, 1f)
                filterPreset = project.optString("filterPreset", "Original").takeIf { it in listOf("Original", "Vivid", "Warm", "Mono") } ?: "Original"
                playbackSpeed = project.optDouble("playbackSpeed", 1.0).toFloat().coerceIn(0.5f, 2f)
                previewResizeMode = project.optInt("previewResizeMode", AspectRatioFrameLayout.RESIZE_MODE_FIT)
                    .takeIf { it in listOf(AspectRatioFrameLayout.RESIZE_MODE_FIT, AspectRatioFrameLayout.RESIZE_MODE_ZOOM, AspectRatioFrameLayout.RESIZE_MODE_FILL) }
                    ?: AspectRatioFrameLayout.RESIZE_MODE_FIT
                previewVolume = project.optDouble("previewVolume", 1.0).toFloat().coerceIn(0f, 1f)
                previewMuted = project.optBoolean("previewMuted", false)
                backgroundAudioVolume = project.optDouble("backgroundAudioVolume", 0.7).toFloat().coerceIn(0f, 1f)
                audioPreviewLooping = project.optBoolean("audioPreviewLooping", true)
                durationMs = 0L
                positionMs = 0L
                Toast.makeText(context, "Project open ho gaya", Toast.LENGTH_LONG).show()
            } catch (error: Exception) {
                Toast.makeText(context, "Project open failed: ${error.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    val player = remember(selectedVideo) {
        selectedVideo?.let { uri ->
            ExoPlayer.Builder(context).build().apply {
                setMediaItem(MediaItem.fromUri(uri))
                prepare()
                playWhenReady = false
            }
        }
    }
    val audioPlayer = remember(selectedAudio) {
        selectedAudio?.let { uri ->
            ExoPlayer.Builder(context).build().apply {
                setMediaItem(MediaItem.fromUri(uri))
                repeatMode = if (audioPreviewLooping) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                volume = backgroundAudioVolume
                prepare()
                playWhenReady = false
            }
        }
    }
    var audioPreviewPlaying by remember { mutableStateOf(false) }

    fun selectTimelineClip(clip: TimelineVideoClip) {
        val sameSource = selectedVideo == clip.uri
        player?.pause()
        selectedSegmentId = clip.id
        selectedVideo = clip.uri
        trimStart = clip.startMs
        trimEnd = clip.endMs
        positionMs = clip.startMs
        if (sameSource) {
            durationMs = player?.duration?.takeIf { it > 0L } ?: durationMs
            player?.seekTo(clip.startMs)
        } else {
            durationMs = 0L
        }
    }

    fun updateSelectedSegmentRange(startMs: Long, endMs: Long) {
        val index = videoSegments.indexOfFirst { it.id == selectedSegmentId }
        if (index >= 0 && endMs > startMs) {
            val current = videoSegments[index]
            videoSegments[index] = current.copy(startMs = startMs, endMs = endMs)
        }
        trimStart = startMs
        trimEnd = endMs
    }

    fun splitSelectedClipAtPlayhead() {
        val index = videoSegments.indexOfFirst { it.id == selectedSegmentId }
        val clip = videoSegments.getOrNull(index)
        val cutPosition = player?.currentPosition?.coerceAtLeast(0L) ?: positionMs
        if (clip == null || clip.endMs <= clip.startMs ||
            cutPosition - clip.startMs < 1_000L || clip.endMs - cutPosition < 1_000L ||
            clip.endMs - clip.startMs > 600_000L) {
            Toast.makeText(context, "Playhead ko selected clip ke beech mein rakhein", Toast.LENGTH_SHORT).show()
            return
        }
        val split = splitTimelineVideoClip(clip, cutPosition)
        if (split == null) {
            Toast.makeText(context, "Cut point clip range ke bahar hai", Toast.LENGTH_SHORT).show()
            return
        }
        val (left, right) = split
        videoSegments[index] = left
        videoSegments.add(index + 1, right)
        selectedSegmentId = right.id
        trimStart = right.startMs
        trimEnd = right.endMs
        positionMs = cutPosition
        player?.pause()
        player?.seekTo(cutPosition)
        Toast.makeText(context, "Razor split: 2 independent timeline clips", Toast.LENGTH_SHORT).show()
    }
    DisposableEffect(audioPlayer) {
        onDispose {
            audioPlayer?.release()
            audioPreviewPlaying = false
        }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) {
                    durationMs = player?.duration?.coerceAtLeast(0L) ?: 0L
                    val activeIndex = videoSegments.indexOfFirst { it.id == selectedSegmentId }
                    val activeClip = videoSegments.getOrNull(activeIndex)
                    if (activeClip != null) {
                        val start = activeClip.startMs.coerceIn(0L, (durationMs - 1L).coerceAtLeast(0L))
                        val end = activeClip.endMs.takeIf { it > start && it <= durationMs } ?: durationMs
                        if (activeClip.endMs != end) videoSegments[activeIndex] = activeClip.copy(endMs = end)
                        trimStart = start
                        trimEnd = end
                        positionMs = start
                        player?.seekTo(start)
                        if (autoPlayAfterClipSwitch) {
                            autoPlayAfterClipSwitch = false
                            player?.play()
                        }
                    } else {
                        trimStart = trimStart.coerceIn(0L, (durationMs - 1L).coerceAtLeast(0L))
                        trimEnd = if (trimEnd <= trimStart || trimEnd > durationMs) durationMs else trimEnd
                    }
                }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                positionMs = player?.currentPosition ?: 0L
            }
        }
        player?.addListener(listener)
        onDispose {
            player?.removeListener(listener)
            player?.release()
        }
    }

    LaunchedEffect(player, selectedSegmentId, playbackSpeed, previewVolume, previewMuted) {
        val activePlayer = player ?: return@LaunchedEffect
        activePlayer.setPlaybackSpeed(playbackSpeed)
        activePlayer.volume = if (previewMuted) 0f else previewVolume
        while (true) {
            if (activePlayer.isPlaying) {
                val clip = videoSegments.firstOrNull { it.id == selectedSegmentId }
                val current = activePlayer.currentPosition.coerceAtLeast(0L)
                if (clip != null && clip.endMs > clip.startMs && current >= clip.endMs) {
                    val nextClip = nextTimelineVideoClip(videoSegments.toList(), clip.id)
                    activePlayer.pause()
                    if (nextClip == null) {
                        activePlayer.seekTo(clip.startMs)
                        positionMs = clip.startMs
                    } else {
                        selectedSegmentId = nextClip.id
                        trimStart = nextClip.startMs
                        trimEnd = nextClip.endMs
                        positionMs = nextClip.startMs
                        if (selectedVideo == nextClip.uri) {
                            activePlayer.seekTo(nextClip.startMs)
                            activePlayer.play()
                        } else {
                            autoPlayAfterClipSwitch = true
                            selectedVideo = nextClip.uri
                        }
                    }
                } else {
                    positionMs = current
                }
            }
            kotlinx.coroutines.delay(200)
        }
    }

    LaunchedEffect(audioPlayer, audioPreviewLooping, backgroundAudioVolume) {
        audioPlayer?.repeatMode = if (audioPreviewLooping) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        audioPlayer?.volume = backgroundAudioVolume
    }

    fun saveExportToGallery(file: File): String {
        if (!file.exists() || file.length() <= 0L) {
            throw IllegalStateException("Export file missing or empty")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, file.name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Shabnam Premiere Studio")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val uri = context.contentResolver.insert(collection, values)
                ?: throw IllegalStateException("Gallery entry create nahi hua")
            try {
                context.contentResolver.openOutputStream(uri)?.use { output ->
                    file.inputStream().use { input -> input.copyTo(output) }
                } ?: throw IllegalStateException("Gallery file open nahi hua")
                val ready = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                context.contentResolver.update(uri, ready, null, null)
                return uri.toString()
            } catch (error: Exception) {
                context.contentResolver.delete(uri, null, null)
                throw error
            }
        }
        return file.absolutePath
    }

    fun exportTrim() {
        if (selectedVideo == null || videoSegments.isEmpty()) return
        if (videoSegments.any { it.endMs <= it.startMs }) {
            Toast.makeText(context, "Video duration load ho rahi hai. Thodi der baad export karein.", Toast.LENGTH_SHORT).show()
            return
        }
        val activeClip = videoSegments.firstOrNull { it.id == selectedSegmentId }
        if (activeClip == null || trimEnd <= trimStart || trimStart < 0L || trimEnd > durationMs) {
            Toast.makeText(context, "Valid timeline clip range select karein", Toast.LENGTH_SHORT).show()
            return
        }
        val outputDir = context.getExternalFilesDir(null) ?: context.filesDir
        val output = File(outputDir, "Shabnam_Edit_${System.currentTimeMillis()}.mp4")
        val exportWidth = player?.videoSize?.width?.takeIf { it > 0 } ?: 1080
        val sourceHeight = player?.videoSize?.height?.takeIf { it > 0 } ?: 1920
        val targetHeight = exportHeight
        val shortSide = minOf(exportWidth, sourceHeight).toFloat()
        val bitmapOverlays = mutableListOf<androidx.media3.effect.TextureOverlay>()
        if (titleText.isNotBlank()) {
            val titleBitmap = Bitmap.createBitmap(exportWidth, sourceHeight, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(titleBitmap)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = titleColors[titleColorIndex]
                alpha = (titleOpacity * 255f).toInt().coerceIn(0, 255)
                textSize = titleSizeSp * 2f
                typeface = when (titleStyleIndex) { 1 -> Typeface.create(Typeface.DEFAULT, Typeface.NORMAL); 2 -> Typeface.create(Typeface.DEFAULT, Typeface.ITALIC); else -> Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
                textAlign = Paint.Align.CENTER
                setShadowLayer(5f, 2f, 2f, android.graphics.Color.BLACK)
            }
            val maxWidth = exportWidth * 0.87f
            val measured = paint.measureText(titleText)
            val scale = if (measured > maxWidth) maxWidth / measured else 1f
            canvas.save()
            val column = titlePositionIndex % 3
            val row = titlePositionIndex / 3
            val centerX = when (column) { 0 -> exportWidth * 0.045f + paint.measureText(titleText) / 2f + 28f; 1 -> exportWidth / 2f; else -> exportWidth - paint.measureText(titleText) / 2f - exportWidth * 0.045f }
            val baseline = when (row) { 0 -> sourceHeight * 0.08f + titleSizeSp * 2f; 1 -> sourceHeight * 0.5f + titleSizeSp; else -> sourceHeight * 0.9f }
            canvas.scale(scale, scale, centerX, baseline)
            val textWidth = paint.measureText(titleText)
            val left = centerX - textWidth / 2f - 28f
            val right = centerX + textWidth / 2f + 28f
            if (titleBackgroundEnabled) {
                val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.argb(165, 0, 0, 0) }
                canvas.drawRoundRect(left, baseline - (titleSizeSp * 2f) - 28f, right, baseline + 30f, 18f, 18f, bg)
            }
            canvas.drawText(titleText, centerX, baseline, paint)
            canvas.restore()
            bitmapOverlays.add(BitmapOverlay.createStaticBitmapOverlay(titleBitmap))
        }
        imageUris.forEachIndexed { overlayIndex, imageUri ->
            try {
                context.contentResolver.openInputStream(imageUri)?.use { stream ->
                    BitmapFactory.decodeStream(stream)?.let { source ->
                        val stickerCanvasBitmap = Bitmap.createBitmap(exportWidth, sourceHeight, Bitmap.Config.ARGB_8888)
                        val stickerCanvas = Canvas(stickerCanvasBitmap)
                        val stickerPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                        val maxSide = stickerSizeDp * shortSide / 360f
                        val ratio = minOf(maxSide / source.width, maxSide / source.height)
                        val width = source.width * ratio
                        val height = source.height * ratio
                        val position = (stickerPositionIndex + overlayIndex) % 9
                        val column = position % 3
                        val row = position / 3
                        val left = when (column) { 0 -> shortSide * 0.045f; 1 -> (exportWidth - width) / 2f; else -> exportWidth - width - shortSide * 0.045f }
                        val top = when (row) { 0 -> shortSide * 0.045f; 1 -> (sourceHeight - height) / 2f; else -> sourceHeight - height - shortSide * 0.14f }
                        stickerCanvas.drawBitmap(source, null, android.graphics.RectF(left, top, left + width, top + height), stickerPaint)
                        bitmapOverlays.add(BitmapOverlay.createStaticBitmapOverlay(stickerCanvasBitmap))
                        source.recycle()
                    }
                }
            } catch (error: Exception) {
                Toast.makeText(context, "Overlay ${overlayIndex + 1} load nahi hua", Toast.LENGTH_SHORT).show()
            }
        }
        val exportVideoEffects = mutableListOf<androidx.media3.common.Effect>()
        if (qualityEnhanceEnabled) {
            exportVideoEffects.add(Contrast(qualityEnhanceStrength * 0.35f))
            exportVideoEffects.add(HslAdjustment.Builder()
                .adjustSaturation(qualityEnhanceStrength * 25f)
                .adjustLightness(qualityEnhanceStrength * 5f)
                .build())
        }
        when (filterPreset) {
            "Vivid" -> {
                exportVideoEffects.add(Contrast(0.18f))
                exportVideoEffects.add(HslAdjustment.Builder().adjustSaturation(35f).build())
            }
            "Warm" -> exportVideoEffects.add(HslAdjustment.Builder().adjustHue(8f).adjustSaturation(12f).adjustLightness(4f).build())
            "Mono" -> exportVideoEffects.add(HslAdjustment.Builder().adjustSaturation(-100f).build())
        }
        if (bitmapOverlays.isNotEmpty()) exportVideoEffects.add(OverlayEffect(bitmapOverlays))
        exportVideoEffects.add(Presentation.createForHeight(targetHeight))
        // Build one clipped Media3 item for every independent timeline segment.
        val audioLayersToMix = audioUris.toList()
        val videoSequenceBuilder = EditedMediaItemSequence.Builder()
        videoSegments.toList().forEach { clip ->
            val clippedItem = MediaItem.Builder()
                .setUri(clip.uri)
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(clip.startMs)
                        .setEndPositionMs(clip.endMs)
                        .build()
                ).build()
            val timelineItem = EditedMediaItem.Builder(clippedItem)
                .setEffects(Effects(emptyList(), exportVideoEffects.toMutableList()))
                .build()
            videoSequenceBuilder.addItem(timelineItem)
        }
        val videoSequence = videoSequenceBuilder.build()
        val sequences = mutableListOf(videoSequence)
        audioLayersToMix.forEachIndexed { layerIndex, audioUri ->
            // Each layer starts at the beginning and loops to cover the video sequence.
            // Gain is kept independent per layer; the master music gain applies uniformly.
            val trackGain = audioTrackVolumes[audioUri.toString()] ?: 1f
            val layerGain = (backgroundAudioVolume * trackGain / audioLayersToMix.size.coerceAtLeast(1)).coerceIn(0f, 1f)
            val audioGain = Pcm16GainAudioProcessor(layerGain)
            val audioEdited = EditedMediaItem.Builder(MediaItem.fromUri(audioUri))
                .setEffects(Effects(listOf(audioGain), emptyList()))
                .build()
            val audioSequence = EditedMediaItemSequence.Builder()
                .addItem(audioEdited)
                .setIsLooping(true)
                .build()
            sequences.add(audioSequence)
        }
        val composition = Composition.Builder(sequences).build()
        exporting = true
        exportMessage = when {
            audioLayersToMix.isNotEmpty() -> "Mixing ${audioLayersToMix.size} audio tracks with video..."
            titleText.isNotBlank() && selectedImage != null -> "Exporting video with title and image overlay..."
            selectedImage != null -> "Exporting video with image overlay..."
            titleText.isBlank() -> "Exporting trimmed video..."
            else -> "Exporting video with title overlay..."
        }
        val transformer = Transformer.Builder(context)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: androidx.media3.transformer.Composition, exportResult: ExportResult) {
                    exporting = false
                    try {
                        if (!output.exists() || output.length() <= 0L) {
                            throw IllegalStateException("Transformer completed without a valid MP4 file")
                        }
                        saveExportToGallery(output)
                        exportMessage = "Saved to Gallery / Movies / Shabnam Premiere Studio: " + output.name
                        Toast.makeText(context, "Video Gallery mein save ho gaya", Toast.LENGTH_LONG).show()
                    } catch (error: Exception) {
                        exportMessage = "Export ready in app storage; Gallery copy failed: " + (error.message ?: "Unknown error")
                        Toast.makeText(context, "Gallery mein save nahi hua", Toast.LENGTH_LONG).show()
                    }
                }
                override fun onError(
                    composition: androidx.media3.transformer.Composition,
                    exportResult: ExportResult,
                    exportException: ExportException
                ) {
                    exporting = false
                    output.delete()
                    exportMessage = "Export failed: " + (exportException.message ?: "Unknown error")
                    Toast.makeText(context, "Export failed", Toast.LENGTH_LONG).show()
                }
            }).build()
        try {
            transformer.start(composition, output.absolutePath)
        } catch (error: Exception) {
            exporting = false
            output.delete()
            exportMessage = "Export could not start: " + (error.message ?: "Unknown error")
            Toast.makeText(context, "Export start nahi hua", Toast.LENGTH_LONG).show()
        }
    }

    Surface(Modifier.fillMaxSize(), color = Color(0xFF101116)) {
        Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 88.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("SHABNAM", color = Color(0xFF9B91FF), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Text("Premiere Studio", fontSize = 21.sp, fontWeight = FontWeight.Bold)
                }
                Text("v0.3.0", color = Color.LightGray, fontSize = 12.sp)
            }
            Spacer(Modifier.height(10.dp))
            if (videoUris.isEmpty()) {
                Spacer(Modifier.height(28.dp))
                Text("PROJECT", color = Color(0xFF9B91FF), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Text("Start a professional editing session", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(16.dp))
                Card(Modifier.fillMaxWidth().height(116.dp).clickable { picker.launch(arrayOf("video/*", "audio/*", "image/*")) }, colors = CardDefaults.cardColors(containerColor = Color(0xFF252833)), shape = RoundedCornerShape(10.dp)) {
                    Row(Modifier.fillMaxSize().padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Add, null, tint = Color(0xFF9B91FF), modifier = Modifier.size(36.dp))
                        Spacer(Modifier.width(14.dp))
                        Column {
                            Text("New Project", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                            Text("Import footage, audio and graphics", color = Color.LightGray, fontSize = 12.sp)
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedButton(onClick = { openProjectLauncher.launch(arrayOf("application/json", "text/json")) }, modifier = Modifier.fillMaxWidth()) { Text("Open Existing Project") }
                Text("Project panel  •  Sequence timeline  •  Effects and export workspace", color = Color.Gray, fontSize = 11.sp)
            } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("×", color = Color.White, fontSize = 27.sp)
                Text("HELP", color = Color.LightGray, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                Text("SHABNAM  /  PRO EDITOR", color = Color(0xFF55C8C0), fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                Spacer(Modifier.weight(1f))
                var showResolutionMenu by remember { mutableStateOf(false) }
                Box {
                    TextButton(onClick = { showResolutionMenu = true }) { Text("${exportHeight}P ▾", color = Color.White, fontSize = 12.sp) }
                    DropdownMenu(expanded = showResolutionMenu, onDismissRequest = { showResolutionMenu = false }) {
                        listOf(480, 720, 1080).forEach { height ->
                            DropdownMenuItem(text = { Text("${height}P") }, onClick = { exportHeight = height; showResolutionMenu = false })
                        }
                    }
                }
                Button(onClick = { exportTrim() }, enabled = selectedVideo != null && durationMs > 1L && !exporting) {
                    Text(if (exporting) "Exporting" else "Export")
                }
            }
            Card(Modifier.fillMaxWidth().height(300.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFF242424)), shape = RoundedCornerShape(3.dp)) {
                Box(Modifier.fillMaxSize()) {
                    if (player != null) {
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { PlayerView(it).apply { this.player = player; useController = false; resizeMode = previewResizeMode; setShutterBackgroundColor(android.graphics.Color.TRANSPARENT) } },
                            update = { it.player = player; it.resizeMode = previewResizeMode; it.useController = false }
                        )
                    } else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Import video to start editing", color = Color.LightGray) }
                    imageUris.forEachIndexed { overlayIndex, imageUri ->
                        val overlayPosition = (stickerPositionIndex + overlayIndex) % stickerAlignments.size
                        AndroidView(
                            modifier = Modifier.align(stickerAlignments[overlayPosition])
                                .padding(12.dp).size(stickerSizeDp.dp),
                            factory = { viewContext ->
                                ImageView(viewContext).apply {
                                    scaleType = ImageView.ScaleType.FIT_CENTER
                                    setImageURI(imageUri)
                                }
                            },
                            update = { it.setImageURI(imageUri) }
                        )
                    }
                    if (titleText.isNotBlank()) {
                        Text(text = titleText, color = Color(titleColors[titleColorIndex]).copy(alpha = titleOpacity), fontSize = titleSizeSp.sp,
                            fontWeight = if (titleStyleIndex == 1) FontWeight.Normal else FontWeight.Bold,
                            fontStyle = if (titleStyleIndex == 2) FontStyle.Italic else FontStyle.Normal,
                            modifier = Modifier.align(titleAlignments[titlePositionIndex]).padding(12.dp)
                                .then(if (titleBackgroundEnabled) Modifier.background(Color(0x99000000), RoundedCornerShape(8.dp)) else Modifier)
                                .padding(horizontal = 14.dp, vertical = 8.dp))
                    }
                    Row(Modifier.align(Alignment.Center).fillMaxWidth().padding(horizontal = 22.dp),
                        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("◀|", color = Color.White, fontSize = 25.sp,
                            modifier = Modifier.clickable {
                                val index = videoSegments.indexOfFirst { it.id == selectedSegmentId }
                                if (index > 0) selectTimelineClip(videoSegments[index - 1])
                                else player?.seekTo(trimStart)
                            })
                        Text("↶ 5", color = Color.White, fontSize = 21.sp,
                            modifier = Modifier.clickable { player?.let { it.seekTo((it.currentPosition - 5_000L).coerceAtLeast(0L)) } })
                        Box(Modifier.size(58.dp).background(Color.White, RoundedCornerShape(50)), contentAlignment = Alignment.Center) {
                            Text(if (player?.isPlaying == true) "Ⅱ" else "▶", color = Color(0xFF242424), fontSize = 28.sp,
                                modifier = Modifier.clickable { player?.let { if (it.isPlaying) it.pause() else it.play() } })
                        }
                        Text("↷ 15", color = Color.White, fontSize = 21.sp,
                            modifier = Modifier.clickable { player?.let { it.seekTo((it.currentPosition + 15_000L).coerceAtMost(it.duration.coerceAtLeast(0L))) } })
                        Text("|▶", color = Color.Gray, fontSize = 25.sp,
                            modifier = Modifier.clickable {
                                val index = videoSegments.indexOfFirst { it.id == selectedSegmentId }
                                if (index >= 0 && index < videoSegments.lastIndex) selectTimelineClip(videoSegments[index + 1])
                                else player?.seekTo(trimEnd)
                            })
                    }
                    Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color(0x99000000)).padding(horizontal = 14.dp, vertical = 5.dp)) {
                        Slider(value = positionMs.coerceIn(trimStart, trimEnd.coerceAtLeast(trimStart)).toFloat(),
                            onValueChange = { positionMs = it.toLong().coerceIn(trimStart, trimEnd); player?.seekTo(positionMs) },
                            valueRange = trimStart.toFloat()..trimEnd.coerceAtLeast(trimStart + 1L).toFloat(), enabled = player != null && durationMs > 0L && selectedSegmentId != null)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(String.format("%02d:%02d", positionMs / 60000, (positionMs / 1000) % 60), color = Color.White, fontSize = 12.sp)
                            Text(String.format("%02d:%02d", durationMs / 60000, (durationMs / 1000) % 60), color = Color.LightGray, fontSize = 12.sp)
                            Text("SETTINGS", color = Color.LightGray, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
            Text("Playhead: ${positionMs / 1000}s / ${durationMs / 1000}s", color = Color.LightGray, fontSize = 10.sp)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                OutlinedButton(onClick = { saveProjectLauncher.launch("Shabnam_Project.json") }, modifier = Modifier.weight(1f)) { Text("Save") }
                OutlinedButton(onClick = { openProjectLauncher.launch(arrayOf("application/json", "text/json")) }, modifier = Modifier.weight(1f)) { Text("Open") }
                Button(onClick = { picker.launch(arrayOf("video/*", "audio/*", "image/*")) }, modifier = Modifier.weight(1f)) { Icon(Icons.Default.Add, null); Text("Import") }
                OutlinedButton(onClick = { player?.let { if (it.isPlaying) it.pause() else it.play() } }, enabled = player != null, modifier = Modifier.weight(1f)) { Icon(Icons.Default.PlayArrow, null) }
            }
            Spacer(Modifier.height(6.dp))
            val selectedClip = videoSegments.firstOrNull { it.id == selectedSegmentId }
            if (selectedClip != null) {
                Row(
                    Modifier.fillMaxWidth().background(Color(0xFFFFC800), RoundedCornerShape(12.dp))
                        .horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 9.dp),
                    horizontalArrangement = Arrangement.spacedBy(15.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.width(66.dp).clickable {
                        replaceTargetClipId = selectedClip.id
                        picker.launch(arrayOf("video/*"))
                    }, horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("⇄", color = Color(0xFF17191C), fontSize = 23.sp, fontWeight = FontWeight.Bold)
                        Text("Replace", color = Color(0xFF17191C), fontSize = 10.sp)
                    }
                    Column(Modifier.width(66.dp).clickable {
                        if (selectedClip.id in lockedClipIds) {
                            Toast.makeText(context, "Pehle clip unlock karo", Toast.LENGTH_SHORT).show()
                        } else {
                            val frames = clipKeyframes[selectedClip.id].orEmpty()
                            clipKeyframes[selectedClip.id] = (frames + positionMs.coerceIn(selectedClip.startMs, selectedClip.endMs)).distinct().sorted()
                            Toast.makeText(context, "Keyframe ${positionMs / 1000}s par add hua", Toast.LENGTH_SHORT).show()
                        }
                    }, horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("◇", color = Color(0xFF17191C), fontSize = 23.sp)
                        Text("Keyframe", color = Color(0xFF17191C), fontSize = 10.sp)
                    }
                    Column(Modifier.width(66.dp).clickable {
                        val next = if (clipCurves[selectedClip.id] == "Ease") "Linear" else "Ease"
                        clipCurves[selectedClip.id] = next
                        Toast.makeText(context, "Motion curve: $next", Toast.LENGTH_SHORT).show()
                    }, horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("／", color = Color(0xFF17191C), fontSize = 23.sp)
                        Text(clipCurves[selectedClip.id] ?: "Curve", color = Color(0xFF17191C), fontSize = 10.sp)
                    }
                    Column(Modifier.width(66.dp).clickable {
                        if (selectedClip.id in lockedClipIds) lockedClipIds.remove(selectedClip.id) else lockedClipIds.add(selectedClip.id)
                    }, horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(if (selectedClip.id in lockedClipIds) "🔒" else "▣", color = Color(0xFF17191C), fontSize = 23.sp)
                        Text(if (selectedClip.id in lockedClipIds) "Unlock" else "Lock", color = Color(0xFF17191C), fontSize = 10.sp)
                    }
                    Column(Modifier.width(66.dp).clickable {
                        if (selectedClip.id !in lockedClipIds) {
                            val index = videoSegments.indexOfFirst { it.id == selectedClip.id }
                            if (index >= 0) {
                                val copy = selectedClip.copy(id = UUID.randomUUID().toString())
                                videoSegments.add(index + 1, copy)
                                selectedSegmentId = copy.id
                                selectedVideo = copy.uri
                                trimStart = copy.startMs
                                trimEnd = copy.endMs
                                Toast.makeText(context, "Clip duplicate ho gaya", Toast.LENGTH_SHORT).show()
                            }
                        } else Toast.makeText(context, "Locked clip duplicate nahi ho sakta", Toast.LENGTH_SHORT).show()
                    }, horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("▢+", color = Color(0xFF17191C), fontSize = 23.sp)
                        Text("Duplicate", color = Color(0xFF17191C), fontSize = 10.sp)
                    }
                    Column(Modifier.width(66.dp).clickable {
                        if (selectedClip.id !in lockedClipIds) {
                            val index = videoSegments.indexOfFirst { it.id == selectedClip.id }
                            if (index >= 0) {
                                lastDeletedVideo = index to videoSegments.removeAt(index)
                                val next = videoSegments.getOrNull(index) ?: videoSegments.getOrNull(index - 1)
                                selectedSegmentId = next?.id
                                selectedVideo = next?.uri
                                if (next != null) { trimStart = next.startMs; trimEnd = next.endMs; positionMs = next.startMs }
                                else { trimStart = 0L; trimEnd = 0L; durationMs = 0L; positionMs = 0L }
                                Toast.makeText(context, "Clip delete ho gaya — Undo available", Toast.LENGTH_SHORT).show()
                            }
                        } else Toast.makeText(context, "Locked clip delete nahi ho sakta", Toast.LENGTH_SHORT).show()
                    }, horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("▤", color = Color(0xFF17191C), fontSize = 23.sp)
                        Text("Delete", color = Color(0xFF17191C), fontSize = 10.sp)
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("TIMELINE", color = Color(0xFFB8B9C5), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                lastDeletedVideo?.let { deleted ->
                    Text("UNDO", color = Color(0xFFFFD166), fontSize = 10.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.clickable {
                            val restoreIndex = deleted.first.coerceIn(0, videoSegments.size)
                            videoSegments.add(restoreIndex, deleted.second)
                            if (deleted.second.id !in cutClipIds) cutClipIds.add(deleted.second.id)
                            selectedSegmentId = deleted.second.id
                            selectedVideo = deleted.second.uri
                            trimStart = deleted.second.startMs
                            trimEnd = deleted.second.endMs
                            positionMs = deleted.second.startMs
                            lastDeletedVideo = null
                            player?.pause()
                            player?.seekTo(deleted.second.startMs)
                            Toast.makeText(context, "Clip restore ho gaya", Toast.LENGTH_SHORT).show()
                        }.padding(end = 8.dp))
                }
                Text("Pinch to zoom • ${(timelineZoom * 100).toInt()}%", color = Color(0xFF55C8C0), fontSize = 10.sp)
            }
            Column(Modifier.fillMaxWidth().pointerInput(Unit) {
                detectTransformGestures { _, _, zoomChange, _ ->
                    timelineZoom = (timelineZoom * zoomChange).coerceIn(0.5f, 5f)
                }
            }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("SEC", color = Color.Gray, modifier = Modifier.width(28.dp), fontSize = 9.sp)
                    Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()).height(20.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        val totalSeconds = (videoSegments.sumOf { (it.endMs - it.startMs).coerceAtLeast(0L) } / 1000L).toInt().coerceAtLeast(1)
                        repeat(totalSeconds.coerceAtMost(600) + 1) { second ->
                            Box(Modifier.width((18f * timelineZoom).coerceIn(9f, 90f).dp), contentAlignment = Alignment.CenterStart) {
                                Text("${second}s", color = Color.Gray, fontSize = 8.sp, maxLines = 1)
                            }
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("V1", color = Color.LightGray, modifier = Modifier.width(28.dp), fontSize = 11.sp)
                    Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        videoSegments.forEachIndexed { index, clip ->
                            val selected = clip.id == selectedSegmentId
                            val clipWidth = (((clip.endMs - clip.startMs).coerceAtLeast(1000L) / 1000f) * 18f * timelineZoom).coerceIn(72f, 1200f)
                            Box(Modifier.width(clipWidth.dp).height(62.dp)
                                .background(if (selected) Color(0xFFFFC800) else Color(0xFF343640), RoundedCornerShape(4.dp))
                                .pointerInput(clip.id, slipCutMode, timelineZoom) {
                                    detectTapGestures { tap ->
                                        if (slipCutMode) {
                                            val fraction = (tap.x / size.width.toFloat()).coerceIn(0.001f, 0.999f)
                                            val tapAt = clip.startMs + ((clip.endMs - clip.startMs) * fraction).toLong()
                                            if (slipCutStartMs == null || slipCutStartClipId != clip.id) {
                                                slipCutStartMs = tapAt
                                                slipCutStartClipId = clip.id
                                                Toast.makeText(context, "Start point set. Ab isi clip par end point tap karo.", Toast.LENGTH_SHORT).show()
                                            } else {
                                                val rangeStart = minOf(slipCutStartMs!!, tapAt)
                                                val rangeEnd = maxOf(slipCutStartMs!!, tapAt)
                                                if (rangeEnd - rangeStart < 1_000L) {
                                                    Toast.makeText(context, "Cut range kam se kam 1 second ka hona chahiye", Toast.LENGTH_SHORT).show()
                                                } else if (rangeEnd - rangeStart > 600_000L) {
                                                    slipCutStartMs = null
                                                    slipCutStartClipId = null
                                                    Toast.makeText(context, "Slip Cut range maximum 10 minute ka ho sakta hai. Dobara start point chuno.", Toast.LENGTH_LONG).show()
                                                } else {
                                                    val pieces = mutableListOf<TimelineVideoClip>()
                                                    if (rangeStart > clip.startMs) pieces.add(clip.copy(endMs = rangeStart))
                                                    val removedPart = clip.copy(
                                                        id = UUID.randomUUID().toString(),
                                                        startMs = rangeStart,
                                                        endMs = rangeEnd
                                                    )
                                                    pieces.add(removedPart)
                                                    if (rangeEnd < clip.endMs) pieces.add(clip.copy(
                                                        id = UUID.randomUUID().toString(),
                                                        startMs = rangeEnd
                                                    ))
                                                    videoSegments.removeAt(index)
                                                    videoSegments.addAll(index, pieces)
                                                    cutClipIds.add(removedPart.id)
                                                    selectedSegmentId = removedPart.id
                                                    selectedVideo = clip.uri
                                                    trimStart = removedPart.startMs
                                                    trimEnd = removedPart.endMs
                                                    positionMs = rangeStart
                                                    player?.pause()
                                                    player?.seekTo(rangeStart)
                                                    slipCutStartMs = null
                                                    slipCutStartClipId = null
                                                    slipCutMode = false
                                                    Toast.makeText(context, "Range cut ho gaya. Beech ke segment par tap karke Remove chuno.", Toast.LENGTH_LONG).show()
                                                }
                                            }
                                        } else {
                                            selectTimelineClip(clip)
                                            if (clip.id in cutClipIds) pendingRemoveClipId = clip.id
                                        }
                                    }
                                }, contentAlignment = Alignment.Center) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text((if (clip.id in lockedClipIds) "🔒 " else "") + "CLIP ${index + 1}", color = if (selected) Color(0xFF17191C) else Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                    Text("${clip.startMs / 1000}s–${clip.endMs / 1000}s", color = if (selected) Color(0xFF353535) else Color(0xFFD4E8E6), fontSize = 9.sp)
                                    if (clipKeyframes[clip.id].orEmpty().isNotEmpty()) Text("◇ ${clipKeyframes[clip.id]!!.size}", color = if (selected) Color.DarkGray else Color(0xFF9ED8D1), fontSize = 8.sp)
                                }
                            }
                        }
                        Box(Modifier.size(54.dp, 62.dp).background(Color(0xFF343640), RoundedCornerShape(4.dp))
                            .clickable { picker.launch(arrayOf("video/*")) }, contentAlignment = Alignment.Center) {
                            Text("+", color = Color.White, fontSize = 28.sp)
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().height(48.dp).padding(vertical = 2.dp).background(Color(0xFF252A32), RoundedCornerShape(4.dp)),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("A1", color = Color(0xFF55C8C0), modifier = Modifier.width(28.dp), fontSize = 11.sp)
                    if (audioUris.isEmpty()) {
                        Text("+ Add voice / audio", color = Color.LightGray, fontSize = 11.sp,
                            modifier = Modifier.clickable { picker.launch(arrayOf("audio/*")) }.padding(8.dp))
                    } else Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        audioUris.forEachIndexed { index, uri ->
                            Column(Modifier.width((180f * timelineZoom).coerceIn(110f, 900f).dp).height(42.dp)
                                .background(if (selectedAudio == uri) Color(0xFF245E59) else Color(0xFF263E3D), RoundedCornerShape(4.dp))
                                .clickable { selectedAudio = uri }.padding(horizontal = 5.dp, vertical = 3.dp),
                                verticalArrangement = Arrangement.Center) {
                                Text("♫ VOICE ${index + 1}", color = Color.White, fontSize = 8.sp, maxLines = 1)
                                if (selectedAudio == uri && audioWaveform.isNotEmpty()) {
                                    Row(Modifier.fillMaxWidth().height(20.dp), horizontalArrangement = Arrangement.spacedBy(1.dp),
                                        verticalAlignment = Alignment.CenterVertically) {
                                        audioWaveform.forEach { level ->
                                            Box(Modifier.weight(1f).fillMaxHeight(level.coerceIn(0.08f, 1f))
                                                .background(Color(0xFF55D6C2), RoundedCornerShape(1.dp)))
                                        }
                                    }
                                } else {
                                    Text(if (selectedAudio == uri) "Decoding waveform…" else "Tap to view waveform",
                                        color = Color(0xFFB9D8D4), fontSize = 7.sp, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().height(42.dp).padding(vertical = 2.dp).background(Color(0xFF303030), RoundedCornerShape(4.dp))
                .clickable { picker.launch(arrayOf("image/*")) }.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("▧", color = Color.LightGray, modifier = Modifier.width(28.dp), fontSize = 17.sp)
                if (imageUris.isEmpty()) Text("+ Add overlay", color = Color.LightGray, fontSize = 12.sp)
                else Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    imageUris.forEachIndexed { index, uri -> FilterChip(selected = selectedImage == uri, onClick = { selectedImage = uri }, label = { Text("Overlay ${index + 1}", fontSize = 10.sp) }) }
                }
            }
            Spacer(Modifier.height(8.dp))

        }
        }
        if (showKitsDialog) {
            AlertDialog(
                onDismissRequest = { showKitsDialog = false },
                title = { Text("Video Kits / Presets") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("Original", "Vivid", "Warm", "Mono").forEach { preset ->
                            OutlinedButton(
                                onClick = { filterPreset = preset; showKitsDialog = false },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(if (filterPreset == preset) "✓  $preset" else preset)
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { showKitsDialog = false }) { Text("Close") } }
            )
        }
        if (showTrimDialog) {
            val clip = videoSegments.firstOrNull { it.id == selectedSegmentId }
            if (clip == null) {
                showTrimDialog = false
            } else {
                AlertDialog(
                    onDismissRequest = {
                        trimStart = clip.startMs
                        trimEnd = clip.endMs
                        showTrimDialog = false
                    },
                    title = { Text("Trim clip") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Start: ${trimStart / 1000.0}s")
                            Slider(
                                value = trimStart.coerceIn(clip.startMs, (trimEnd - 1000L).coerceAtLeast(clip.startMs)).toFloat(),
                                onValueChange = { trimStart = it.toLong() },
                                valueRange = clip.startMs.toFloat()..(clip.endMs - 1000L).coerceAtLeast(clip.startMs + 1L).toFloat()
                            )
                            Text("End: ${trimEnd / 1000.0}s")
                            Slider(
                                value = trimEnd.coerceIn((trimStart + 1000L).coerceAtMost(clip.endMs), clip.endMs).toFloat(),
                                onValueChange = { trimEnd = it.toLong() },
                                valueRange = (clip.startMs + 1000L).coerceAtMost(clip.endMs - 1L).toFloat()..clip.endMs.toFloat()
                            )
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            if (trimEnd > trimStart) {
                                val index = videoSegments.indexOfFirst { it.id == clip.id }
                                if (index >= 0) videoSegments[index] = clip.copy(startMs = trimStart, endMs = trimEnd)
                                durationMs = trimEnd
                                positionMs = trimStart
                                player?.pause()
                                player?.seekTo(trimStart)
                            }
                            showTrimDialog = false
                        }) { Text("Apply") }
                    },
                    dismissButton = {
                        TextButton(onClick = {
                            trimStart = clip.startMs
                            trimEnd = clip.endMs
                            showTrimDialog = false
                        }) { Text("Cancel") }
                    }
                )
            }
        }
        pendingRemoveClipId?.let { clipId ->
            val clipToRemove = videoSegments.firstOrNull { it.id == clipId }
            if (clipToRemove == null) {
                pendingRemoveClipId = null
            } else {
                AlertDialog(
                    onDismissRequest = { pendingRemoveClipId = null },
                    title = { Text("Timeline clip") },
                    text = { Text("Selected cut clip ko timeline se remove karna hai?") },
                    confirmButton = {
                        TextButton(onClick = {
                            val removeIndex = videoSegments.indexOfFirst { it.id == clipId }
                            if (removeIndex >= 0) {
                                val removedClip = videoSegments.removeAt(removeIndex)
                                lastDeletedVideo = removeIndex to removedClip
                                cutClipIds.remove(clipId)
                                val next = videoSegments.getOrNull(removeIndex)
                                    ?: videoSegments.getOrNull(removeIndex - 1)
                                if (next != null) {
                                    selectedSegmentId = next.id
                                    selectedVideo = next.uri
                                    trimStart = next.startMs
                                    trimEnd = next.endMs
                                    positionMs = next.startMs
                                    player?.pause()
                                    player?.seekTo(next.startMs)
                                } else {
                                    selectedSegmentId = null
                                    selectedVideo = null
                                    trimStart = 0L
                                    trimEnd = 0L
                                    durationMs = 0L
                                    positionMs = 0L
                                }
                            }
                            pendingRemoveClipId = null
                            Toast.makeText(context, "Clip timeline se remove ho gaya", Toast.LENGTH_SHORT).show()
                        }) { Text("Remove", color = Color(0xFFFF6B6B)) }
                    },
                    dismissButton = {
                        TextButton(onClick = { pendingRemoveClipId = null }) { Text("Cancel") }
                    }
                )
            }
        }
        if (videoUris.isNotEmpty()) {
            Row(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(78.dp)
                    .background(Color(0xFF202226)).navigationBarsPadding()
                    .horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                @Composable fun DockAction(label: String, glyph: String, active: Boolean = false, onClick: () -> Unit) {
                    Column(Modifier.width(68.dp).fillMaxHeight()
                        .background(if (active) Color(0xFF164C4A) else Color.Transparent, RoundedCornerShape(9.dp))
                        .clickable(onClick = onClick).padding(vertical = 5.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        Text(glyph, color = if (active) Color(0xFF55D6C2) else Color(0xFFE0E2E5), fontSize = 23.sp)
                        Text(label, color = if (active) Color(0xFF55D6C2) else Color(0xFFB7BBC2), fontSize = 10.sp)
                    }
                }
                DockAction("Trim", "↔", selectedToolTab == "Trim") { selectedToolTab = "Trim"; showTrimDialog = true }
                DockAction("Split", "✂", selectedToolTab == "Split") {
                    val clip = videoSegments.firstOrNull { it.id == selectedSegmentId }
                    if (clip == null) Toast.makeText(context, "Pehle clip select karo", Toast.LENGTH_SHORT).show()
                    else if (clip.id in lockedClipIds) Toast.makeText(context, "Clip locked hai", Toast.LENGTH_SHORT).show()
                    else if (positionMs - clip.startMs < 1000L || clip.endMs - positionMs < 1000L) {
                        Toast.makeText(context, "Split ke liye dono taraf 1 second chahiye", Toast.LENGTH_SHORT).show()
                    } else {
                        val pieces = splitTimelineVideoClip(clip, positionMs)
                        if (pieces != null) {
                            val index = videoSegments.indexOfFirst { it.id == clip.id }
                            videoSegments[index] = pieces.first
                            videoSegments.add(index + 1, pieces.second)
                            selectedSegmentId = pieces.second.id
                            selectedVideo = pieces.second.uri
                            trimStart = pieces.second.startMs
                            trimEnd = pieces.second.endMs
                            Toast.makeText(context, "Playhead par clip split ho gaya", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                DockAction("Delete", "▤", selectedToolTab == "Delete") {
                    val clip = videoSegments.firstOrNull { it.id == selectedSegmentId }
                    if (clip == null) Toast.makeText(context, "Pehle clip select karo", Toast.LENGTH_SHORT).show()
                    else if (clip.id in lockedClipIds) Toast.makeText(context, "Clip locked hai", Toast.LENGTH_SHORT).show()
                    else {
                        val index = videoSegments.indexOfFirst { it.id == clip.id }
                        if (index >= 0) {
                            lastDeletedVideo = index to videoSegments.removeAt(index)
                            val next = videoSegments.getOrNull(index) ?: videoSegments.getOrNull(index - 1)
                            selectedSegmentId = next?.id
                            selectedVideo = next?.uri
                            if (next != null) { trimStart = next.startMs; trimEnd = next.endMs; positionMs = next.startMs }
                            else { trimStart = 0L; trimEnd = 0L; durationMs = 0L; positionMs = 0L }
                        }
                    }
                }
                DockAction("Cutout", "◉", selectedToolTab == "Cutout") {
                    selectedToolTab = "Cutout"
                    Toast.makeText(context, "AI Cutout engine abhi implement karna baaki hai", Toast.LENGTH_LONG).show()
                }
                DockAction("Kits", "AI", selectedToolTab == "Kits") {
                    selectedToolTab = "Kits"
                    showKitsDialog = true
                }
            }
        }
        }
    }
}
