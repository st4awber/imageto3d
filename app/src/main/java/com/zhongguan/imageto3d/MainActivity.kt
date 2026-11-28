package com.zhongguan.imageto3d

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.zhongguan.imageto3d.ui.nav.AppNavGraph
import com.zhongguan.imageto3d.ui.theme.ImageTo3DTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ImageTo3DTheme {
                AppNavGraph()
            }
        }
    }
}
