package com.khorshidno.callnotes

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import java.io.File

class RecordingService : Service() {
    private var recorder: MediaRecorder? = null
    private var outputPath: String? = null

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "ضبط صدا", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startRecording()
            ACTION_STOP -> stopRecording()
        }
        return START_NOT_STICKY
    }

    private fun startRecording() {
        if (recorder != null) return
        val notification: Notification = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("CallNotes AI")
                .setContentText("ضبط صدا در حال انجام است")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setOngoing(true)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setContentTitle("CallNotes AI")
                .setContentText("ضبط صدا در حال انجام است")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setOngoing(true)
                .build()
        }
        startForeground(NOTIFICATION_ID, notification)

        val folder = File(getExternalFilesDir(null), "Recordings").apply { mkdirs() }
        val file = File(folder, "recording_${System.currentTimeMillis()}.m4a")
        outputPath = file.absolutePath
        try {
            val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioEncodingBitRate(128000)
            r.setAudioSamplingRate(44100)
            r.setOutputFile(file.absolutePath)
            r.prepare()
            r.start()
            recorder = r
            sendBroadcast(Intent(ACTION_STATE).setPackage(packageName).putExtra(EXTRA_RECORDING, true))
        } catch (e: Exception) {
            file.delete()
            stopSelf()
        }
    }

    private fun stopRecording() {
        try {
            recorder?.apply { stop(); reset(); release() }
        } catch (_: Exception) {
            outputPath?.let { File(it).delete() }
        }
        recorder = null
        sendBroadcast(Intent(ACTION_STATE).setPackage(packageName).putExtra(EXTRA_RECORDING, false))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (recorder != null) stopRecording()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "com.khorshidno.callnotes.START_RECORDING"
        const val ACTION_STOP = "com.khorshidno.callnotes.STOP_RECORDING"
        const val ACTION_STATE = "com.khorshidno.callnotes.RECORDING_STATE"
        const val EXTRA_RECORDING = "recording"
        private const val CHANNEL_ID = "callnotes_recording"
        private const val NOTIFICATION_ID = 101
    }
}
