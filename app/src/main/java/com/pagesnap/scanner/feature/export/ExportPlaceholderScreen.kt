package com.pagesnap.scanner.feature.export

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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pagesnap.scanner.core.data.repository.DocumentRepository

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportPlaceholderScreen(
    documentId: String,
    repository: DocumentRepository,
    onBack: () -> Unit
) {
    val document by repository.observeDocument(documentId).collectAsState(initial = null)
    val pages by repository.observePages(documentId).collectAsState(initial = emptyList())

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Export Document") },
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
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = document?.title ?: "Document",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = "${pages.size} original page(s) safely persisted.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = "Validated PDF, Searchable PDF, and DOCX generation will be enabled in Layer 5 after camera capture (Layer 2), conventional CV correction (Layer 3), and on-device OCR (Layer 4).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
