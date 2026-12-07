package com.khorshidno.callnotes

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

class MainActivity : ComponentActivity() {
    private val recordings = mutableStateListOf<File>()
    private var recording by mutableStateOf(false)
    private var isBusy by mutableStateOf(false)
    private var statusMessage by mutableStateOf("")
    private var showSettings by mutableStateOf(false)
    private var showAnalysis by mutableStateOf(false)
    private var apiKeyConfigured by mutableStateOf(false)
    private var summaryModel by mutableStateOf("gpt-6-astra")
    private var resultTitle by mutableStateOf("")
    private var transcriptText by mutableStateOf("")
    private var summaryText by mutableStateOf("")
    private var pendingAnalysis: File? = null
    private var player: MediaPlayer? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result[Manifest.permission.RECORD_AUDIO] == true) beginRecording()
        else Toast.makeText(this, "برای ضبط صدا باید اجازه میکروفون داده شود.", Toast.LENGTH_LONG).show()
    }

    private val importLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importAudio(uri)
    }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            recording = intent?.getBooleanExtra(RecordingService.EXTRA_RECORDING, false) ?: false
            if (!recording) refreshRecordings()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        refreshRecordings()
        apiKeyConfigured = !ApiKeyVault.read(this).isNullOrBlank()
        summaryModel = getSharedPreferences("ai_settings", Context.MODE_PRIVATE)
            .getString("summary_model", "gpt-6-astra") ?: "gpt-6-astra"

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
                    recordings = recordings,
                    recording = recording,
                    isBusy = isBusy,
                    statusMessage = statusMessage,
                    apiKeyConfigured = apiKeyConfigured,
                    summaryModel = summaryModel,
                    showSettings = showSettings,
                    showAnalysis = showAnalysis,
                    resultTitle = resultTitle,
                    transcript = transcriptText,
                    summary = summaryText,
                    onRecord = { requestRecordingPermission() },
                    onStop = { stopRecording() },
                    onRefresh = { refreshRecordings() },
                    onImport = { importLauncher.launch(arrayOf("audio/*")) },
                    onPlay = { play(it) },
                    onAnalyze = { analyze(it) },
                    onOpenSettings = { showSettings = true },
                    onCloseSettings = { showSettings = false },
                    onSaveSettings = { key, model -> saveSettings(key, model) },
                    onClearApiKey = { clearApiKey() },
                    onCloseAnalysis = { showAnalysis = false }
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
        refreshRecordings()
    }

    private fun recordingsFolder(): File =
        File(getExternalFilesDir(null), "Recordings").apply { mkdirs() }

    private fun refreshRecordings() {
        val latest = recordingsFolder().listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".tmp") }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
        recordings.clear()
        recordings.addAll(latest)
    }

    private fun importAudio(uri: Uri) {
        lifecycleScope.launch {
            try {
                statusMessage = "در حال واردکردن فایل صوتی..."
                val imported = withContext(Dispatchers.IO) {
                    val mime = contentResolver.getType(uri).orEmpty()
                    val extension = when {
                        mime.contains("mpeg") -> "mp3"
                        mime.contains("wav") -> "wav"
                        mime.contains("ogg") -> "ogg"
                        mime.contains("webm") -> "webm"
                        mime.contains("mp4") || mime.contains("m4a") -> "m4a"
                        else -> "m4a"
                    }
                    val target = File(recordingsFolder(), "imported_${System.currentTimeMillis()}.$extension")
                    val input = contentResolver.openInputStream(uri)
                        ?: throw IllegalStateException("امکان خواندن فایل انتخاب‌شده وجود ندارد.")
                    input.use { source -> FileOutputStream(target).use { output -> source.copyTo(output) } }
                    if (target.length() > 25L * 1024L * 1024L) {
                        target.delete()
                        throw IllegalStateException("فایل بیشتر از ۲۵ مگابایت است؛ برای تبدیل هوشمند، فایل کوتاه‌تر انتخاب کن.")
                    }
                    target
                }
                refreshRecordings()
                statusMessage = "فایل اضافه شد: ${imported.name}"
            } catch (e: Exception) {
                statusMessage = e.message ?: "واردکردن فایل ناموفق بود."
            }
        }
    }

    private fun saveSettings(apiKey: String, model: String) {
        try {
            if (apiKey.isNotBlank()) ApiKeyVault.save(this, apiKey)
            val actualKey = ApiKeyVault.read(this)
            if (actualKey.isNullOrBlank()) {
                Toast.makeText(this, "برای استفاده از هوش مصنوعی ابتدا کلید API را وارد کن.", Toast.LENGTH_LONG).show()
                return
            }
            summaryModel = model.trim().ifBlank { "gpt-6-astra" }
            getSharedPreferences("ai_settings", Context.MODE_PRIVATE).edit()
                .putString("summary_model", summaryModel)
                .apply()
            apiKeyConfigured = true
            showSettings = false
            Toast.makeText(this, "تنظیمات ذخیره شد.", Toast.LENGTH_SHORT).show()
            val queuedFile = pendingAnalysis
            pendingAnalysis = null
            if (queuedFile != null) analyze(queuedFile)
        } catch (e: Exception) {
            Toast.makeText(this, e.message ?: "ذخیره تنظیمات انجام نشد.", Toast.LENGTH_LONG).show()
        }
    }

    private fun clearApiKey() {
        ApiKeyVault.clear(this)
        apiKeyConfigured = false
        Toast.makeText(this, "کلید API از این دستگاه حذف شد.", Toast.LENGTH_SHORT).show()
    }

    private fun analyze(file: File) {
        val key = ApiKeyVault.read(this)
        if (key.isNullOrBlank()) {
            pendingAnalysis = file
            showSettings = true
            statusMessage = "برای تبدیل صدا به متن و خلاصه‌سازی، کلید API لازم است."
            return
        }
        if (file.length() > 25L * 1024L * 1024L) {
            statusMessage = "حجم فایل بیشتر از ۲۵ مگابایت است. فایل کوتاه‌تر یا فشرده‌تر انتخاب کن."
            return
        }

        lifecycleScope.launch {
            isBusy = true
            statusMessage = "در حال تبدیل گفتار به متن فارسی..."
            try {
                val transcript = AiService.transcribe(file, key)
                statusMessage = "متن آماده شد؛ در حال تهیه خلاصه و استخراج کارها..."
                val summary = AiService.summarize(transcript, key, summaryModel)
                withContext(Dispatchers.IO) {
                    val folder = File(filesDir, "analyses").apply { mkdirs() }
                    File(folder, "${file.nameWithoutExtension}.transcript.txt").writeText(transcript, Charsets.UTF_8)
                    File(folder, "${file.nameWithoutExtension}.summary.txt").writeText(summary, Charsets.UTF_8)
                }
                resultTitle = file.name
                transcriptText = transcript
                summaryText = summary
                showAnalysis = true
                statusMessage = "تبدیل و خلاصه‌سازی با موفقیت انجام شد."
            } catch (e: Exception) {
                statusMessage = e.message ?: "در پردازش فایل خطایی رخ داد."
            } finally {
                isBusy = false
            }
        }
    }

    private fun play(file: File) {
        try {
            player?.release()
            player = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                setOnCompletionListener { it.release(); player = null }
                prepare()
                start()
            }
        } catch (e: Exception) {
            player?.release()
            player = null
            Toast.makeText(this, "پخش فایل انجام نشد: ${e.message ?: ""}", Toast.LENGTH_LONG).show()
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
    recordings: List<File>,
    recording: Boolean,
    isBusy: Boolean,
    statusMessage: String,
    apiKeyConfigured: Boolean,
    summaryModel: String,
    showSettings: Boolean,
    showAnalysis: Boolean,
    resultTitle: String,
    transcript: String,
    summary: String,
    onRecord: () -> Unit,
    onStop: () -> Unit,
    onRefresh: () -> Unit,
    onImport: () -> Unit,
    onPlay: (File) -> Unit,
    onAnalyze: (File) -> Unit,
    onOpenSettings: () -> Unit,
    onCloseSettings: () -> Unit,
    onSaveSettings: (String, String) -> Unit,
    onClearApiKey: () -> Unit,
    onCloseAnalysis: () -> Unit
) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        Column(
            modifier = Modifier.fillMaxSize().padding(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("CallNotes AI", style = MaterialTheme.typography.headlineMedium)
                    Text("ضبط، تبدیل گفتار به متن و خلاصه‌سازی", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = onOpenSettings) {
                    Icon(Icons.Default.Settings, contentDescription = "تنظیمات هوش مصنوعی")
                }
            }

            Spacer(Modifier.height(18.dp))
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(if (recording) "در حال ضبط..." else "آماده ضبط", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(12.dp))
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
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "صدای محیط با میکروفون ضبط می‌شود و هنگام ضبط اعلان قابل مشاهده نمایش داده می‌شود.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("فایل‌های صوتی", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = onRefresh) { Text("تازه‌سازی") }
                TextButton(onClick = onImport) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("افزودن فایل")
                }
            }

            if (!apiKeyConfigured) {
                Text(
                    "برای تبدیل و خلاصه‌سازی، کلید API را از تنظیمات وارد کن.",
                    color = MaterialTheme.colorScheme.tertiary,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (isBusy) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            if (statusMessage.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(statusMessage, style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth())
            }

            Spacer(Modifier.height(8.dp))
            if (recordings.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text("هنوز فایل صوتی نداری. ضبط را شروع کن یا یک فایل وارد کن.")
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(recordings, key = { it.absolutePath }) { file ->
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp)) {
                                Text(file.name, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "%.1f MB".format(file.length() / 1048576.0),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.height(6.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    TextButton(onClick = { onPlay(file) }) {
                                        Icon(Icons.Default.PlayArrow, contentDescription = null)
                                        Text("پخش")
                                    }
                                    Spacer(Modifier.width(6.dp))
                                    FilledTonalButton(onClick = { onAnalyze(file) }, enabled = !isBusy) {
                                        Icon(Icons.Default.AutoAwesome, contentDescription = null)
                                        Spacer(Modifier.width(4.dp))
                                        Text("متن و خلاصه هوشمند")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Text(
                "فایل‌های صوتی در فضای اختصاصی برنامه می‌مانند. ارسال فایل به سرویس هوش مصنوعی فقط با انتخاب دکمه تحلیل انجام می‌شود.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (showSettings) {
            ApiSettingsDialog(
                currentModel = summaryModel,
                keyConfigured = apiKeyConfigured,
                onDismiss = onCloseSettings,
                onSave = onSaveSettings,
                onClear = onClearApiKey
            )
        }

        if (showAnalysis) {
            AlertDialog(
                onDismissRequest = onCloseAnalysis,
                confirmButton = { TextButton(onClick = onCloseAnalysis) { Text("بستن") } },
                title = { Text("نتیجه تحلیل: $resultTitle") },
                text = {
                    Column(
                        Modifier.fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState())
                    ) {
                        Text("خلاصه و نکات مهم", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.height(6.dp))
                        Text(summary)
                        Spacer(Modifier.height(18.dp))
                        HorizontalDivider()
                        Spacer(Modifier.height(12.dp))
                        Text("متن پیاده‌سازی‌شده", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.height(6.dp))
                        Text(transcript)
                    }
                }
            )
        }
    }
}

@Composable
private fun ApiSettingsDialog(
    currentModel: String,
    keyConfigured: Boolean,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit,
    onClear: () -> Unit
) {
    var apiKey by remember { mutableStateOf("") }
    var model by remember(currentModel) { mutableStateOf(currentModel) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("تنظیمات هوش مصنوعی") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    if (keyConfigured) "کلید قبلی به‌صورت رمزگذاری‌شده روی همین گوشی ذخیره شده است. برای جایگزینی، کلید جدید را وارد کن."
                    else "کلید API سرویس را وارد کن. کلید فقط روی همین دستگاه و با Android Keystore رمزگذاری می‌شود."
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("کلید API") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it },
                    label = { Text("مدل خلاصه‌سازی") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    "تبدیل صوت به متن از مدل gpt-transcribe استفاده می‌کند. ارسال فایل نیازمند اینترنت و ممکن است شامل هزینه API باشد.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(apiKey, model) },
                enabled = apiKey.isNotBlank() || keyConfigured
            ) { Text("ذخیره") }
        },
        dismissButton = {
            Row {
                if (keyConfigured) TextButton(onClick = onClear) { Text("حذف کلید") }
                TextButton(onClick = onDismiss) { Text("انصراف") }
            }
        }
    )
}
