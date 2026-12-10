package com.pagesnap.scanner

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.pagesnap.scanner.ui.navigation.PageSnapNavHost
import com.pagesnap.scanner.ui.theme.PageSnapTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as PageSnapApp).container
        setContent {
            PageSnapTheme {
                PageSnapNavHost(container = container)
            }
        }
    }
}
