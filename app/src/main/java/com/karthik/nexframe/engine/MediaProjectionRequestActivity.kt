package com.karthik.nexframe.engine

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle

class MediaProjectionRequestActivity : Activity() {

    companion object {
        private const val REQ_CODE = 4401
        const val EXTRA_START_RECORDING = "start_recording"

        fun launch(context: Context, startRecording: Boolean = false) {
            val intent = Intent(context, MediaProjectionRequestActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(EXTRA_START_RECORDING, startRecording)
            }
            context.startActivity(intent)
        }
    }

    private var startRecordingAfter = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startRecordingAfter = intent.getBooleanExtra(EXTRA_START_RECORDING, false)
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CODE)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_CODE && resultCode == RESULT_OK && data != null) {
            val svcIntent = Intent(this, FrameEngineService::class.java).apply {
                action = if (startRecordingAfter) {
                    FrameEngineService.ACTION_START_WITH_RECORDING
                } else {
                    FrameEngineService.ACTION_START_ENGINE
                }
                putExtra(FrameEngineService.EXTRA_RESULT_CODE, resultCode)
                putExtra(FrameEngineService.EXTRA_DATA, data)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(svcIntent)
            } else {
                startService(svcIntent)
            }
        }
        finish()
    }
}
