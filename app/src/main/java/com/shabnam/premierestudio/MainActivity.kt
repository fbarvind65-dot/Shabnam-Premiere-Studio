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
    val imageUris = remember { mutableStateListOf<Uri>() }
    var selectedImage by remember { mutableStateOf<Uri?>(null) }
    var stickerSizeDp by remember { mutableFloatStateOf(88f) }
    var stickerPositionIndex by remember { mutableIntStateOf(8) }
    val stickerAlignments = listOf(Alignment.TopStart, Alignment.TopCenter, Alignment.TopEnd, Alignment.CenterStart, Alignment.Center, Alignment.CenterEnd, Alignment.BottomStart, Alignment.BottomCenter, Alignment.BottomEnd)
    var selectedVideo by remember { mutableStateOf<Uri?>(null) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var positionMs by remember { mutableLongStateOf(0L) }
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
                "video" -> if (uri !in videoUris) {
                    videoUris.add(uri)
                    val clip = TimelineVideoClip(uri = uri, startMs = 0L, endMs = 0L)
                    videoSegments.add(clip)
                    if (selectedVideo == null) {
                        selectedVideo = uri
                        selectedSegmentId = clip.id
                    }
                    loadSegmentDuration(clip)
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
            cutPosition <= clip.startMs || cutPosition >= clip.endMs) {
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
                OutlinedButton(onClick = { saveProjectLauncher.launch("Shabnam_Project.json") }, modifier = Modifier.weight(1f)) { Text("Save Project") }
                OutlinedButton(onClick = { openProjectLauncher.launch(arrayOf("application/json", "text/json")) }, modifier = Modifier.weight(1f)) { Text("Open Project") }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Button(onClick = { picker.launch(arrayOf("video/*", "audio/*", "image/*")) }, modifier = Modifier.weight(1f)) { Icon(Icons.Default.Add, null); Text(" Import") }
                OutlinedButton(onClick = { player?.let { if (it.isPlaying) it.pause() else it.play() } }, enabled = player != null, modifier = Modifier.weight(1f)) { Icon(Icons.Default.PlayArrow, null); Text(" Play / Pause") }
            }
            Spacer(Modifier.height(10.dp))
            Text("TIMELINE", color = Color(0xFFB8B9C5), fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("V1", color = Color.LightGray, modifier = Modifier.width(28.dp), fontSize = 11.sp)
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    videoSegments.forEachIndexed { index, clip ->
                        val selected = clip.id == selectedSegmentId
                        Box(Modifier.width(120.dp).height(56.dp).background(if (selected) Color(0xFF168D88) else Color(0xFF343640), RoundedCornerShape(4.dp))
                            .clickable { selectTimelineClip(clip) }, contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("CLIP ${index + 1}", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                Text("${clip.startMs / 1000}s–${clip.endMs / 1000}s", color = Color(0xFFD4E8E6), fontSize = 9.sp)
                            }
                        }
                    }
                    Box(Modifier.size(54.dp, 56.dp).background(Color(0xFF343640), RoundedCornerShape(4.dp)).clickable { picker.launch(arrayOf("video/*")) },
                        contentAlignment = Alignment.Center) { Text("+", color = Color.White, fontSize = 28.sp) }
                }
            }
            Row(Modifier.fillMaxWidth().height(44.dp).padding(vertical = 2.dp).background(Color(0xFF303030), RoundedCornerShape(4.dp))
                .clickable { picker.launch(arrayOf("audio/*")) }.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("♫", color = Color.LightGray, modifier = Modifier.width(28.dp), fontSize = 18.sp)
                if (audioUris.isEmpty()) Text("+ Add audio", color = Color.LightGray, fontSize = 12.sp)
                else Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    audioUris.forEachIndexed { index, uri -> FilterChip(selected = selectedAudio == uri, onClick = { selectedAudio = uri }, label = { Text("Audio ${index + 1}", fontSize = 10.sp) }) }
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

            if (showAdvancedControls) {
                Text("${selectedToolTab.uppercase()} TOOLS", color = Color(0xFFB8B9C5), fontSize = 11.sp, fontWeight = FontWeight.Bold)

                Text("Select a tool and edit its settings below", color = Color.LightGray, fontSize = 11.sp)
                when (selectedToolTab) {
                    "Edit" -> {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(onClick = { splitSelectedClipAtPlayhead() }, enabled = selectedSegmentId != null && positionMs > trimStart && positionMs < trimEnd && !exporting, modifier = Modifier.weight(1f)) { Icon(Icons.Default.ContentCut, null); Text(" Razor Split") }
                            OutlinedButton(onClick = { player?.seekTo(trimStart); positionMs = trimStart }, enabled = selectedSegmentId != null, modifier = Modifier.weight(1f)) { Text("Go to Start") }
                        }
                        Text("Selected clip: ${trimStart / 1000}s – ${trimEnd / 1000}s", color = Color.LightGray, fontSize = 11.sp)
                        Text("Move playhead to the exact cut point", color = Color.Gray, fontSize = 10.sp)
                        Slider(
                            value = positionMs.coerceIn(trimStart, trimEnd.coerceAtLeast(trimStart)).toFloat(),
                            onValueChange = { value ->
                                positionMs = value.toLong()
                                player?.seekTo(positionMs)
                            },
                            valueRange = trimStart.toFloat()..trimEnd.coerceAtLeast(trimStart + 1L).toFloat(),
                            enabled = selectedSegmentId != null && trimEnd > trimStart && !exporting
                        )
                        Text("Cut at ${positionMs / 1000.0}s", color = Color(0xFF55D6C2), fontSize = 11.sp)
                    }
                    "Audio" -> {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Button(onClick = { picker.launch(arrayOf("audio/*")) }, modifier = Modifier.weight(1f)) { Icon(Icons.Default.Add, null); Text(" Add Audio") }
                            OutlinedButton(onClick = { audioPlayer?.let { if (it.isPlaying) it.pause() else it.play() } }, enabled = selectedAudio != null, modifier = Modifier.weight(1f)) { Text("Preview Track") }
                        }
                        Text("Tracks: ${audioUris.size} • Master volume ${(backgroundAudioVolume * 100).toInt()}%", color = Color.LightGray, fontSize = 11.sp)
                        audioUris.forEachIndexed { index, uri ->
                            Text("Track ${index + 1} volume: ${((audioTrackVolumes[uri.toString()] ?: 1f) * 100).toInt()}%", color = Color.LightGray, fontSize = 10.sp)
                            Slider(value = audioTrackVolumes[uri.toString()] ?: 1f, onValueChange = { audioTrackVolumes[uri.toString()] = it }, valueRange = 0f..1f)
                        }
                    }
                    "Text" -> {
                        OutlinedTextField(value = titleText, onValueChange = { titleText = it }, label = { Text("Add text to video") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                        Text("Size ${titleSizeSp.toInt()} • Opacity ${(titleOpacity * 100).toInt()}%", color = Color.LightGray, fontSize = 11.sp)
                    }
                    "Overlay" -> {
                        Button(onClick = { picker.launch(arrayOf("image/*")) }, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Default.Image, null); Text(" Add Image / Overlay") }
                        Text("Image layers: ${imageUris.size}", color = Color.LightGray, fontSize = 11.sp)
                    }
                    "Effects" -> {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("Color and contrast enhancement", color = Color.LightGray, modifier = Modifier.weight(1f), fontSize = 11.sp)
                            FilterChip(selected = qualityEnhanceEnabled, onClick = { qualityEnhanceEnabled = !qualityEnhanceEnabled }, label = { Text(if (qualityEnhanceEnabled) "ON" else "OFF") })
                        }
                        if (qualityEnhanceEnabled) Slider(value = qualityEnhanceStrength, onValueChange = { qualityEnhanceStrength = it }, valueRange = 0f..1f)
                    }
                    "Captions" -> {
                        OutlinedTextField(value = titleText, onValueChange = { titleText = it }, label = { Text("Caption text") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                        Text("Caption uses the video text overlay; set its position to bottom-center below.", color = Color.LightGray, fontSize = 10.sp)
                        FilterChip(selected = titlePositionIndex == 7, onClick = { titlePositionIndex = 7 }, label = { Text("Bottom Center") })
                    }
                }
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Speed", color = Color.LightGray, fontSize = 11.sp)
                listOf(0.5f, 1f, 1.5f, 2f).forEach { speed ->
                    FilterChip(
                        selected = playbackSpeed == speed,
                        onClick = {
                            playbackSpeed = speed
                            player?.setPlaybackSpeed(speed)
                        },
                        label = { Text("${speed}x", fontSize = 10.sp) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Frame", color = Color.LightGray, fontSize = 11.sp)
                listOf("Fit" to AspectRatioFrameLayout.RESIZE_MODE_FIT, "Zoom" to AspectRatioFrameLayout.RESIZE_MODE_ZOOM, "Stretch" to AspectRatioFrameLayout.RESIZE_MODE_FILL).forEach { (label, mode) ->
                    FilterChip(selected = previewResizeMode == mode, onClick = { previewResizeMode = mode }, label = { Text(label, fontSize = 10.sp) })
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Preview audio", color = Color.LightGray, fontSize = 11.sp)
                TextButton(onClick = {
                    previewMuted = !previewMuted
                    player?.volume = if (previewMuted) 0f else previewVolume
                }, enabled = player != null) {
                    Text(if (previewMuted) "Unmute" else "Mute", fontSize = 11.sp)
                }
                Slider(
                    value = previewVolume,
                    onValueChange = {
                        previewVolume = it
                        if (!previewMuted) player?.volume = it
                    },
                    valueRange = 0f..1f,
                    enabled = player != null,
                    modifier = Modifier.weight(1f)
                )
            }
            OutlinedTextField(
                value = titleText,
                onValueChange = { titleText = it },
                label = { Text("Preview title text") },
                placeholder = { Text("Type a title to preview") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Title background", color = Color.LightGray, fontSize = 10.sp, modifier = Modifier.weight(1f))
                FilterChip(selected = titleBackgroundEnabled, onClick = { titleBackgroundEnabled = !titleBackgroundEnabled }, label = { Text(if (titleBackgroundEnabled) "ON" else "OFF") })
            }
            Text("Title color", color = Color.LightGray, fontSize = 10.sp)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                listOf("White", "Yellow", "Cyan", "Red", "Green").forEachIndexed { index, name ->
                    FilterChip(selected = titleColorIndex == index, onClick = { titleColorIndex = index }, label = { Text(name, fontSize = 9.sp) })
                }
            }
            Text("Title size: ${titleSizeSp.toInt()} sp", color = Color.Gray, fontSize = 10.sp)
            Slider(value = titleSizeSp, onValueChange = { titleSizeSp = it }, valueRange = 18f..56f)
            Text("Title opacity: ${(titleOpacity * 100).toInt()}%", color = Color.LightGray, fontSize = 10.sp)
            Slider(value = titleOpacity, onValueChange = { titleOpacity = it }, valueRange = 0.2f..1f)
            Text("Title position", color = Color.LightGray, fontSize = 10.sp)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("TL", "TC", "TR", "ML", "C", "MR", "BL", "BC", "BR").forEachIndexed { index, label ->
                    FilterChip(selected = titlePositionIndex == index, onClick = { titlePositionIndex = index }, label = { Text(label, fontSize = 9.sp) })
                }
            }
            Text("Font style", color = Color.LightGray, fontSize = 10.sp)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                titleStyles.forEachIndexed { index, style ->
                    FilterChip(selected = titleStyleIndex == index, onClick = { titleStyleIndex = index }, label = { Text(style, fontSize = 10.sp) })
                }
            }
            Text("Title position, color, size, opacity, background and font style are included in export.", color = Color.Gray, fontSize = 10.sp)
            Spacer(Modifier.height(8.dp))
            Text("TIMELINE • Tap a clip to select", color = Color(0xFFB8B9C5), fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("V1", color = Color.LightGray, modifier = Modifier.width(28.dp), fontSize = 11.sp)
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    videoSegments.forEachIndexed { index, clip ->
                        val selected = clip.id == selectedSegmentId
                        Box(
                            Modifier.width(100.dp).height(40.dp)
                                .background(if (selected) Color(0xFF8D80F5) else Color(0xFF35466F), RoundedCornerShape(6.dp))
                                .clickable { selectTimelineClip(clip) }.padding(5.dp),
                            contentAlignment = Alignment.Center
                        ) { Text("Clip ${index + 1} • ${clip.startMs / 1000}-${clip.endMs / 1000}s", color = Color.White, fontSize = 9.sp) }
                    }
                    if (videoSegments.isEmpty()) Text("Empty", color = Color.Gray, fontSize = 11.sp)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("A1", color = Color.LightGray, modifier = Modifier.width(28.dp), fontSize = 11.sp)
                Text(
                    if (selectedAudio == null) "No background audio selected" else "Selected: ${selectedAudio?.lastPathSegment ?: "Audio clip"}",
                    color = Color(0xFF55D6C2), fontSize = 11.sp, modifier = Modifier.weight(1f)
                )
                if (audioUris.isNotEmpty()) {
                    TextButton(onClick = {
                        audioPlayer?.pause()
                        audioPreviewPlaying = false
                        selectedAudio?.let { removed -> audioUris.remove(removed); audioTrackVolumes.remove(removed.toString()) }
                        selectedAudio = audioUris.firstOrNull()
                    }) { Text("Remove", fontSize = 10.sp) }
                    TextButton(onClick = {
                        audioPlayer?.let { preview ->
                            if (preview.isPlaying) {
                                preview.pause()
                                audioPreviewPlaying = false
                            } else {
                                preview.seekTo(0)
                                preview.play()
                                audioPreviewPlaying = true
                            }
                        }
                    }) { Text(if (audioPreviewPlaying) "Pause" else "Preview", fontSize = 10.sp) }
                }
            }
            if (audioUris.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("Music volume", color = Color.LightGray, fontSize = 10.sp)
                    audioUris.forEachIndexed { index, audioUri ->
                        FilterChip(
                            selected = selectedAudio == audioUri,
                            onClick = {
                                audioPlayer?.pause()
                                audioPreviewPlaying = false
                                selectedAudio = audioUri
                            },
                            label = { Text("Audio " + (index + 1), fontSize = 10.sp) }
                        )
                    }

                    Slider(
                        value = backgroundAudioVolume,
                        onValueChange = {
                            backgroundAudioVolume = it
                            audioPlayer?.volume = it
                        },
                        valueRange = 0f..1f,
                        modifier = Modifier.weight(1f)
                    )
                    Text("${(backgroundAudioVolume * 100).toInt()}%", color = Color.LightGray, fontSize = 10.sp)
                    FilterChip(
                        selected = audioPreviewLooping,
                        onClick = {
                            audioPreviewLooping = !audioPreviewLooping
                            audioPlayer?.repeatMode = if (audioPreviewLooping) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                        },
                        label = { Text("Loop", fontSize = 10.sp) }
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("I1", color = Color.LightGray, modifier = Modifier.width(28.dp), fontSize = 11.sp)
                Text("${imageUris.size} image(s)", color = Color(0xFFD4A16A), fontSize = 11.sp)
            }
            if (imageUris.isNotEmpty() || selectedVideo != null) {
                Text("Choose image overlay (bottom-right)", color = Color.LightGray, fontSize = 10.sp)
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    imageUris.forEachIndexed { index, imageUri ->
                        FilterChip(
                            selected = selectedImage == imageUri,
                            onClick = { selectedImage = imageUri },
                            label = { Text("Image ${index + 1}", fontSize = 10.sp) }
                        )
                    }
                    TextButton(onClick = { selectedImage = null }) { Text("No overlay", fontSize = 10.sp) }
                }
                Text("Sticker position", color = Color.LightGray, fontSize = 10.sp)
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf("TL", "TC", "TR", "ML", "C", "MR", "BL", "BC", "BR").forEachIndexed { index, label ->
                        FilterChip(selected = stickerPositionIndex == index, onClick = { stickerPositionIndex = index }, label = { Text(label, fontSize = 9.sp) })
                    }
                }
                Text("Sticker size", color = Color.LightGray, fontSize = 10.sp)
                Slider(
                    value = stickerSizeDp,
                    onValueChange = { stickerSizeDp = it },
                    valueRange = 48f..180f
                )
                Text("Selected image preview and export size can be adjusted.", color = Color.Gray, fontSize = 10.sp)
                Button(
                    onClick = {
                        val sourceUri = selectedImage
                        if (sourceUri != null && !aiUpscaleBusy) {
                            aiUpscaleBusy = true
                            aiUpscaleStatus = "Loading offline AI model..."
                            editorScope.launch {
                                try {
                                    val enhanced = withContext(Dispatchers.IO) {
                                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                        context.contentResolver.openInputStream(sourceUri)?.use {
                                            BitmapFactory.decodeStream(it, null, bounds)
                                        }
                                        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Image could not be read" }
                                        var sample = 1
                                        while (bounds.outWidth / sample > 512 || bounds.outHeight / sample > 512) sample *= 2
                                        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                                        val decoded = context.contentResolver.openInputStream(sourceUri)?.use {
                                            BitmapFactory.decodeStream(it, null, opts)
                                        } ?: error("Image decode failed")
                                        val input = if (decoded.width > 512 || decoded.height > 512) {
                                            val scale = minOf(512f / decoded.width, 512f / decoded.height)
                                            Bitmap.createScaledBitmap(decoded, (decoded.width * scale).toInt().coerceAtLeast(1), (decoded.height * scale).toInt().coerceAtLeast(1), true).also {
                                                if (it !== decoded) decoded.recycle()
                                            }
                                        } else decoded
                                        val output = RealEsrganUpscaler(context).use { it.upscale(input) }
                                        input.recycle()
                                        output
                                    }
                                    val saved = withContext(Dispatchers.IO) {
                                        val values = ContentValues().apply {
                                            put(MediaStore.Images.Media.DISPLAY_NAME, "Shabnam_AI_4x_${System.currentTimeMillis()}.jpg")
                                            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Shabnam Premiere Studio")
                                            }
                                        }
                                        val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                                            ?: error("Could not create output image")
                                        try {
                                            context.contentResolver.openOutputStream(uri)?.use { stream ->
                                                if (!enhanced.compress(Bitmap.CompressFormat.JPEG, 94, stream)) error("Image save failed")
                                            } ?: error("Could not open output file")
                                            uri
                                        } catch (error: Exception) {
                                            context.contentResolver.delete(uri, null, null)
                                            throw error
                                        } finally {
                                            enhanced.recycle()
                                        }
                                    }
                                    aiUpscaleStatus = "AI 4x image saved to Gallery: $saved"
                                    Toast.makeText(context, "AI 4x image saved in Pictures", Toast.LENGTH_LONG).show()
                                } catch (error: Exception) {
                                    aiUpscaleStatus = "AI upscale failed: ${error.message ?: "unknown error"}"
                                } finally {
                                    aiUpscaleBusy = false
                                }
                            }
                        }
                    },
                    enabled = selectedImage != null && !aiUpscaleBusy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (aiUpscaleBusy) "AI 4x processing..." else "AI 4x Upscale Selected Image")
                }
                Text(aiUpscaleStatus, color = Color.Gray, fontSize = 10.sp)
                Button(
                    onClick = {
                        val sourceUri = selectedVideo
                        if (sourceUri != null && !aiVideoBusy && !exporting) {
                            aiVideoBusy = true
                            aiVideoProgress = 0f
                            aiVideoStatus = "Starting offline AI video frame processing..."
                            editorScope.launch {
                                var resultFile: File? = null
                                try {
                                    resultFile = withContext(Dispatchers.IO) {
                                        var lastReportedProgress = 0f
                                        AiVideoEnhancer(context).enhance(sourceUri) { progress ->
                                            if (progress >= lastReportedProgress + 0.02f || progress >= 1f) {
                                                lastReportedProgress = progress
                                                editorScope.launch { aiVideoProgress = progress }
                                            }
                                        }
                                    }
                                    withContext(Dispatchers.IO) { saveExportToGallery(resultFile!!) }
                                    aiVideoStatus = "AI video saved to Movies/Shabnam Premiere Studio"
                                    Toast.makeText(context, "AI enhanced video saved", Toast.LENGTH_LONG).show()
                                } catch (error: Exception) {
                                    aiVideoStatus = "AI video failed: " + (error.message ?: "unknown error")
                                } finally {
                                    resultFile?.delete()
                                    aiVideoBusy = false
                                }
                            }
                        }
                    },
                    enabled = selectedVideo != null && !aiVideoBusy && !exporting,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (aiVideoBusy) "AI video processing..." else "AI Enhance Selected Video")
                }
                if (aiVideoBusy) {
                    LinearProgressIndicator(progress = { aiVideoProgress }, modifier = Modifier.fillMaxWidth())
                    Text((aiVideoProgress * 100).toInt().toString() + "% • Processing every video frame on device", color = Color.Gray, fontSize = 10.sp)
                }
                Text(aiVideoStatus, color = Color.Gray, fontSize = 10.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = {
                        val i = videoSegments.indexOfFirst { it.id == selectedSegmentId }
                        if (i > 0) {
                            val item = videoSegments.removeAt(i)
                            videoSegments.add(i - 1, item)
                        }
                    }, enabled = videoSegments.indexOfFirst { it.id == selectedSegmentId } > 0, modifier = Modifier.weight(1f)
                ) { Icon(Icons.Default.KeyboardArrowUp, null); Text("Move") }
                OutlinedButton(
                    onClick = {
                        val i = videoSegments.indexOfFirst { it.id == selectedSegmentId }
                        if (i >= 0 && i < videoSegments.lastIndex) {
                            val item = videoSegments.removeAt(i)
                            videoSegments.add(i + 1, item)
                        }
                    }, enabled = videoSegments.indexOfFirst { it.id == selectedSegmentId } in 0 until videoSegments.size - 1, modifier = Modifier.weight(1f)
                ) { Icon(Icons.Default.KeyboardArrowDown, null); Text("Move") }
                OutlinedButton(
                    onClick = {
                        val index = videoSegments.indexOfFirst { it.id == selectedSegmentId }
                        if (index >= 0) {
                            val removed = videoSegments.removeAt(index)
                            lastDeletedVideo = index to removed
                            val next = videoSegments.getOrNull(index.coerceAtMost(videoSegments.lastIndex))
                                ?: videoSegments.lastOrNull()
                            if (next != null) selectTimelineClip(next) else {
                                selectedSegmentId = null
                                selectedVideo = null
                                durationMs = 0L
                                positionMs = 0L
                                trimStart = 0L
                                trimEnd = 0L
                            }
                        }
                    }, enabled = selectedSegmentId != null, modifier = Modifier.weight(1f)
                ) { Icon(Icons.Default.Delete, null); Text("Delete") }
            }
            OutlinedButton(
                onClick = {
                    lastDeletedVideo?.let { (index, clip) ->
                        videoSegments.add(index.coerceIn(0, videoSegments.size), clip)
                        selectTimelineClip(clip)
                        lastDeletedVideo = null
                    }
                },
                enabled = lastDeletedVideo != null,
                modifier = Modifier.fillMaxWidth()
            ) { Text("Undo last deleted clip") }
            Text("VIDEO QUALITY ENHANCE", color = Color(0xFFB8B9C5), fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Color / contrast enhancement", color = Color.LightGray, fontSize = 11.sp, modifier = Modifier.weight(1f))
                FilterChip(selected = qualityEnhanceEnabled, onClick = { qualityEnhanceEnabled = !qualityEnhanceEnabled }, label = { Text(if (qualityEnhanceEnabled) "ON" else "OFF") })
            }
            if (qualityEnhanceEnabled) {
                Text("Enhancement strength: ${(qualityEnhanceStrength * 100).toInt()}%", color = Color.Gray, fontSize = 10.sp)
                Slider(value = qualityEnhanceStrength, onValueChange = { qualityEnhanceStrength = it }, valueRange = 0f..1f)
            }
            Text("Color, contrast and lightness enhancement is applied on export. AI face restoration and true detail recovery need a separate neural model.", color = Color.Gray, fontSize = 10.sp)
            Text("EXPORT QUALITY", color = Color(0xFFB8B9C5), fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(480, 720, 1080).forEach { height ->
                    FilterChip(selected = exportHeight == height, onClick = { exportHeight = height }, label = { Text("${height}p") }, modifier = Modifier.weight(1f))
                }
            }
            Text("Selected resolution: ${exportHeight}p • Aspect ratio preserved", color = Color.Gray, fontSize = 10.sp)
            Text("RAZOR / SPLIT", color = Color(0xFFB8B9C5), fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Text("Playhead: ${positionMs / 1000}s • Selected clip: ${trimStart / 1000}s–${trimEnd / 1000}s", color = Color.LightGray, fontSize = 11.sp)
            OutlinedButton(
                onClick = { splitSelectedClipAtPlayhead() },
                enabled = selectedSegmentId != null && positionMs > trimStart && positionMs < trimEnd && !exporting,
                modifier = Modifier.fillMaxWidth()
            ) { Text("✂  Razor Split at Playhead") }
            Text("TRIM SELECTED TIMELINE CLIP", color = Color(0xFFB8B9C5), fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Text("Start: ${trimStart / 1000}s  •  End: ${trimEnd / 1000}s  •  Source duration: ${durationMs / 1000}s", color = Color.LightGray, fontSize = 11.sp)
            Text("Trim start", color = Color.Gray, fontSize = 10.sp)
            Slider(value = if (durationMs > 0) trimStart.toFloat() else 0f, onValueChange = {
                val newStart = it.toLong().coerceAtMost((trimEnd - 1).coerceAtLeast(0L))
                updateSelectedSegmentRange(newStart, trimEnd)
            }, valueRange = 0f..durationMs.coerceAtLeast(1L).toFloat(), enabled = durationMs > 1L && selectedSegmentId != null)
            Text("Trim end", color = Color.Gray, fontSize = 10.sp)
            Slider(value = if (durationMs > 0) trimEnd.toFloat() else 0f, onValueChange = {
                val newEnd = it.toLong().coerceAtLeast(trimStart + 1).coerceAtMost(durationMs)
                updateSelectedSegmentRange(trimStart, newEnd)
            }, valueRange = 0f..durationMs.coerceAtLeast(1L).toFloat(), enabled = durationMs > 1L && selectedSegmentId != null)
            Button(onClick = { exportTrim() }, enabled = selectedVideo != null && durationMs > 1L && !exporting, modifier = Modifier.fillMaxWidth()) {
                Text(if (exporting) "Exporting..." else "Export trimmed video")
            }
            Text(exportMessage, color = Color.Gray, fontSize = 10.sp)
            Text("Local editing • Gallery export • 30 FPS project", color = Color(0xFF55D6C2), fontSize = 10.sp)
        }
        }
        }
        if (videoUris.isNotEmpty()) {
            val editorTools = listOf(
                "Edit", "Audio", "Text", "Overlay", "Effects", "Filters",
                "Chroma Key", "Enhance", "Stabilize", "Speed", "Reverse",
                "Crop", "Rotate", "Mirror", "Mask", "Blur", "Transitions",
                "Keyframes", "Voiceover", "Noise Reduce", "Color", "Captions",
                "Stickers", "Background", "Mosaic", "Freeze Frame", "Extract Audio",
                "Volume", "Fade", "Aspect Ratio", "AI Tools", "Export"
            )
            LazyRow(
                modifier = Modifier.align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(76.dp)
                    .background(Color(0xFF202226))
                    .navigationBarsPadding(),
                contentPadding = PaddingValues(horizontal = 3.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                items(editorTools) { tab ->
                    val tabIcon = when (tab) {
                        "Edit", "Crop", "Rotate", "Mirror", "Reverse", "Freeze Frame" -> Icons.Default.ContentCut
                        "Audio", "Voiceover", "Noise Reduce", "Extract Audio", "Volume", "Fade" -> Icons.Default.MusicNote
                        "Text", "Captions" -> Icons.Default.TextFields
                        "Overlay", "Stickers", "Background", "Mosaic", "Mask" -> Icons.Default.Image
                        "Effects", "Filters", "Chroma Key", "Enhance", "Stabilize", "Blur", "Transitions", "Keyframes", "Color", "AI Tools" -> Icons.Default.AutoAwesome
                        else -> Icons.Default.Subtitles
                    }
                    val selected = selectedToolTab == tab
                    Column(
                        Modifier.width(72.dp).fillMaxHeight()
                            .background(if (selected) Color(0xFF164C4A) else Color.Transparent, RoundedCornerShape(8.dp))
                            .clickable { selectedToolTab = tab; showAdvancedControls = true }
                            .padding(horizontal = 3.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(tabIcon, contentDescription = tab,
                            tint = if (selected) Color(0xFF55D6C2) else Color(0xFFB7BBC2),
                            modifier = Modifier.size(22.dp))
                        Spacer(Modifier.height(4.dp))
                        Text(tab, color = if (selected) Color(0xFF55D6C2) else Color(0xFFB7BBC2),
                            fontSize = 9.sp, maxLines = 2, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    }
                }
            }
        }
        }
    }
}
