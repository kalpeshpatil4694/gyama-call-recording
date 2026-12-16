package com.gyama.generated.callrecording

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import com.gyama.generated.callrecording.engine.RecordingRepository
import com.gyama.generated.callrecording.ui.CallRecordingApp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        RecordingRepository.init(this)
        enableEdgeToEdge()
        setContent {
            MaterialTheme {
                CallRecordingApp()
            }
        }
    }
}
