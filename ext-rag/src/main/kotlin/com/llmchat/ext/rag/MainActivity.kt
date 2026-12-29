package com.llmchat.ext.rag

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.llmchat.mcp.McpExtensionConstants
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = SqliteRagVectorStore(applicationContext)

        setContent {
            MaterialTheme {
                val scope = rememberCoroutineScope()
                var docCount by remember { mutableIntStateOf(0) }
                var chunkCount by remember { mutableIntStateOf(0) }
                var status by remember { mutableStateOf("Ready") }

                suspend fun refreshStats() {
                    val docs = store.listDocuments()
                    docCount = docs.size
                    chunkCount = docs.sumOf { it.chunkCount }
                }

                LaunchedEffect(Unit) {
                    refreshStats()
                }

                Surface(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = "Local SQLite RAG Extension",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "AIDL Service Action:\n${McpExtensionConstants.ACTION_EXTENSION_SERVICE}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Text("Indexed documents: $docCount")
                        Text("Stored vector chunks: $chunkCount")
                        Text("Status: $status", color = MaterialTheme.colorScheme.primary)
                        Spacer(modifier = Modifier.height(16.dp))
                        Button(onClick = {
                            scope.launch {
                                refreshStats()
                                status = "Refreshed"
                            }
                        }) {
                            Text("Refresh Stats")
                        }
                    }
                }
            }
        }
    }
}
