package com.shabnam.premierestudio

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xFF9285FF),
                secondary = Color(0xFF55D6C2),
                background = Color(0xFF101116),
                surface = Color(0xFF1A1C24)
            )) { EditorHome() }
        }
    }
}

@Composable
private fun EditorHome() {
    val media = remember { mutableStateListOf<Uri>() }
    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> media.addAll(uris) }

    Surface(Modifier.fillMaxSize(), color = Color(0xFF101116)) {
        Column(Modifier.fillMaxSize().padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("SHABNAM", color = Color(0xFF9B91FF), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Text("Premiere Studio", fontSize = 23.sp, fontWeight = FontWeight.Bold)
                }
                Text("v0.1.0", color = Color.LightGray, fontSize = 12.sp)
            }
            Spacer(Modifier.height(14.dp))
            Card(Modifier.fillMaxWidth().weight(1f), colors = CardDefaults.cardColors(containerColor = Color(0xFF08090D))) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.PlayArrow, null, tint = Color(0xFF9B91FF), modifier = Modifier.size(54.dp))
                        Text(if (media.isEmpty()) "Preview monitor" else "${media.size} media item(s) imported")
                        Text("Video preview engine is next", color = Color.Gray, fontSize = 12.sp)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(onClick = { picker.launch(arrayOf("video/*", "audio/*", "image/*")) }, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.Add, null); Text(" Import media")
                }
                OutlinedButton(onClick = {}, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.ContentCut, null); Text(" Edit tools")
                }
            }
            Spacer(Modifier.height(14.dp))
            Text("TIMELINE", color = Color(0xFFB8B9C5), fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            TrackLane("V1  Video", Color(0xFF5366A8), media.size)
            Spacer(Modifier.height(6.dp))
            TrackLane("A1  Audio", Color(0xFF287D75), 0)
            Spacer(Modifier.height(6.dp))
            TrackLane("T1  Titles", Color(0xFF8A633E), 0)
            Spacer(Modifier.height(10.dp))
            HorizontalDivider(color = Color(0xFF30323B))
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Project • 30 FPS", color = Color.LightGray, fontSize = 12.sp)
                Text("Local device storage", color = Color(0xFF55D6C2), fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun TrackLane(title: String, tint: Color, clipCount: Int) {
    Row(
        Modifier.fillMaxWidth().height(54.dp).background(Color(0xFF1B1D26), RoundedCornerShape(8.dp)).padding(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, color = Color.LightGray, fontSize = 11.sp, modifier = Modifier.padding(end = 8.dp))
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            repeat(clipCount.coerceAtMost(12)) { index ->
                Box(Modifier.size(74.dp, 38.dp).background(tint, RoundedCornerShape(5.dp)), contentAlignment = Alignment.Center) {
                    Text("Clip ${index + 1}", color = Color.White, fontSize = 10.sp)
                }
            }
            if (clipCount == 0) Text("Empty track", color = Color.DarkGray, fontSize = 11.sp)
        }
    }
}
