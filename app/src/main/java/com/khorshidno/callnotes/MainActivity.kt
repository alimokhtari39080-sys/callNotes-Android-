package com.khorshidno.callnotes

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import java.io.File

class MainActivity : ComponentActivity() {
    private var recording by mutableStateOf(false)
    private var player: MediaPlayer? = null
    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result[Manifest.permission.RECORD_AUDIO] == true) beginRecording()
    }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            recording = intent?.getBooleanExtra(RecordingService.EXTRA_RECORDING, false) ?: false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val filter = IntentFilter(RecordingService.ACTION_STATE)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(stateReceiver, filter, RECEIVER_NOT_EXPORTED)
        else @Suppress("DEPRECATION") registerReceiver(stateReceiver, filter)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = androidx.compose.ui.graphics.Color(0xFFD6B36A),
                background = androidx.compose.ui.graphics.Color(0xFF111116),
                surface = androidx.compose.ui.graphics.Color(0xFF1D1D25)
            )) {
                NotesScreen(
                    recording = recording,
                    onRecord = { requestRecordingPermission() },
                    onStop = { stopRecording() },
                    onRefresh = { refreshList() },
                    onPlay = { play(it) },
                    recordings = remember { mutableStateListOf<File>() }.also { list ->
                        list.clear()
                        list.addAll(recordingFiles())
                    }
                )
            }
        }
    }

    private fun requestRecordingPermission() {
        val permissions = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        if (permissions.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }) {
            beginRecording()
        } else permissionLauncher.launch(permissions.toTypedArray())
    }

    private fun beginRecording() {
        val intent = Intent(this, RecordingService::class.java).setAction(RecordingService.ACTION_START)
        ContextCompat.startForegroundService(this, intent)
        recording = true
    }

    private fun stopRecording() {
        startService(Intent(this, RecordingService::class.java).setAction(RecordingService.ACTION_STOP))
        recording = false
    }

    private fun recordingFiles(): List<File> =
        File(getExternalFilesDir(null), "Recordings").listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() } ?: emptyList()

    private fun refreshList() { /* list is refreshed when screen is recreated */ }

    private fun play(file: File) {
        player?.release()
        player = MediaPlayer().apply {
            setDataSource(file.absolutePath)
            setOnCompletionListener { it.release(); player = null }
            prepare()
            start()
        }
    }

    override fun onDestroy() {
        try { unregisterReceiver(stateReceiver) } catch (_: Exception) {}
        player?.release()
        super.onDestroy()
    }
}

@Composable
private fun NotesScreen(
    recording: Boolean,
    onRecord: () -> Unit,
    onStop: () -> Unit,
    onRefresh: () -> Unit,
    onPlay: (File) -> Unit,
    recordings: List<File>
) {
    var refreshKey by remember { mutableIntStateOf(0) }
    Column(
        modifier = Modifier.fillMaxSize().padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("CallNotes AI", style = MaterialTheme.typography.headlineMedium)
        Text("ضبط صدا و مدیریت یادداشت‌های صوتی", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(28.dp))
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(if (recording) "در حال ضبط..." else "آماده ضبط")
                Spacer(Modifier.height(16.dp))
                if (recording) {
                    FilledTonalButton(onClick = onStop) {
                        Icon(Icons.Default.Stop, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("توقف ضبط")
                    }
                } else {
                    Button(onClick = onRecord) {
                        Icon(Icons.Default.Mic, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("شروع ضبط")
                    }
                }
                Text("ضبط فقط با میکروفون و با نمایش اعلان فعال انجام می‌شود.", style = MaterialTheme.typography.bodySmall)
            }
        }
        Spacer(Modifier.height(24.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("فایل‌های ضبط‌شده", style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = { refreshKey++; onRefresh() }) { Text("تازه‌سازی") }
        }
        key(refreshKey) {
            LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(recordings, key = { it.absolutePath }) { file ->
                    Card(Modifier.fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(file.name)
                                Text("%.1f MB".format(file.length() / 1048576.0), style = MaterialTheme.typography.bodySmall)
                            }
                            IconButton(onClick = { onPlay(file) }) {
                                Icon(Icons.Default.PlayArrow, contentDescription = "پخش")
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Text("نسخه اولیه: تبدیل فایل ضبط‌شده به متن و خلاصه‌سازی هوشمند در مرحله بعد اضافه می‌شود.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
