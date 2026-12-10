package com.example

import android.graphics.Color
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import androidx.fragment.app.FragmentActivity
import com.example.diagnostics.CrashFileLogger
import com.example.ui.AppNavigation
import com.example.ui.theme.IQTradingTheme

class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val showCrashNotice = mutableStateOf(CrashFileLogger.consumePendingCrashNotice(this))
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        setContent {
            IQTradingTheme {
                AppNavigation()
                if (showCrashNotice.value) {
                    AlertDialog(
                        onDismissRequest = { showCrashNotice.value = false },
                        title = { Text("พบข้อผิดพลาดจากการใช้งานครั้งก่อน") },
                        text = {
                            Text(
                                "แอปบันทึกรายละเอียดการขัดข้องไว้ในไฟล์ภายในเครื่อง " +
                                    "diagnostics/crash.log กรุณาตรวจสอบก่อนใช้งานคำสั่ง LIVE"
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = { showCrashNotice.value = false }) {
                                Text("รับทราบ")
                            }
                        }
                    )
                }
            }
        }
    }
}
