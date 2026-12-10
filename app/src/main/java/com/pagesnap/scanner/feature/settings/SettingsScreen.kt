package com.pagesnap.scanner.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pagesnap.scanner.core.storage.PageFileStorage
import com.pagesnap.scanner.core.storage.StorageStats

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    storage: PageFileStorage,
    onBack: () -> Unit
) {
    val stats by produceState<StorageStats?>(initialValue = null) {
        value = storage.getStorageStats()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text("Local Storage", style = MaterialTheme.typography.titleMedium)
                    val usedMb = (stats?.totalAppBytes ?: 0L) / (1024.0 * 1024.0)
                    val freeMb = (stats?.availableFreeBytes ?: 0L) / (1024.0 * 1024.0)
                    Text(
                        text = String.format("App scans used: %.2f MB · Free space: %.0f MB", usedMb, freeMb),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text("Privacy & Offline Processing", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = "All scanned pages, database records, and future CV/OCR/PDF exports run 100% locally on your device. No account or cloud upload is required.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
