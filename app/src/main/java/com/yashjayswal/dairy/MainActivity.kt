package com.yashjayswal.dairy

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.BrightnessAuto
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import androidx.compose.ui.graphics.vector.ImageVector
import com.yashjayswal.dairy.ai.llm.GemmaInferenceEngine
import com.yashjayswal.dairy.ai.rag.RagRetriever
import com.yashjayswal.dairy.data.repository.EntryRepository
import com.yashjayswal.dairy.ui.calendar.CalendarScreen
import com.yashjayswal.dairy.ui.chat.ChatScreen
import com.yashjayswal.dairy.ui.entry.EntryScreen
import com.yashjayswal.dairy.ui.theme.DairyTheme
import com.yashjayswal.dairy.ui.theme.ThemeMode
import com.yashjayswal.dairy.ui.theme.ThemePreferences

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as DairyApplication
        setContent {
            var themeMode by remember { mutableStateOf(ThemePreferences.load(this)) }

            DairyTheme(themeMode) {
                Surface {
                    DairyApp(
                        entryRepository = app.entryRepository,
                        ragRetriever = app.ragRetriever,
                        getGemmaInferenceEngine = app::gemmaInferenceEngine,
                        themeMode = themeMode,
                        onToggleTheme = {
                            themeMode = themeMode.next()
                            ThemePreferences.save(this, themeMode)
                        }
                    )
                }
            }
        }
    }
}

private enum class Screen(val label: String, val icon: ImageVector) {
    ENTRY("Write", Icons.Filled.Edit),
    CALENDAR("Calendar", Icons.Filled.CalendarMonth),
    CHAT("Ask", Icons.AutoMirrored.Filled.Chat)
}

private fun ThemeMode.icon(): ImageVector = when (this) {
    ThemeMode.SYSTEM -> Icons.Filled.BrightnessAuto
    ThemeMode.LIGHT -> Icons.Filled.LightMode
    ThemeMode.DARK -> Icons.Filled.DarkMode
}

private fun ThemeMode.description(): String = when (this) {
    ThemeMode.SYSTEM -> "Theme: follows system, tap to switch to light"
    ThemeMode.LIGHT -> "Theme: light, tap to switch to dark"
    ThemeMode.DARK -> "Theme: dark, tap to switch to system"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DairyApp(
    entryRepository: EntryRepository,
    ragRetriever: RagRetriever,
    getGemmaInferenceEngine: suspend () -> GemmaInferenceEngine,
    themeMode: ThemeMode,
    onToggleTheme: () -> Unit
) {
    var screen by remember { mutableStateOf(Screen.ENTRY) }
    var menuOpen by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) scope.launch { exportBackup(context, entryRepository, uri) }
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) scope.launch { importBackup(context, entryRepository, uri) }
    }

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text("dAIry") },
                actions = {
                    IconButton(onClick = onToggleTheme) {
                        Icon(themeMode.icon(), contentDescription = themeMode.description())
                    }
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(Icons.Filled.MoreVert, contentDescription = "More options")
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text("Export backup") },
                            onClick = {
                                menuOpen = false
                                exportLauncher.launch("dairy-backup-${LocalDate.now()}.json")
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Import backup") },
                            onClick = {
                                menuOpen = false
                                importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                            }
                        )
                    }
                },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors()
            )
        },
        bottomBar = {
            NavigationBar {
                Screen.entries.forEach { option ->
                    NavigationBarItem(
                        selected = screen == option,
                        onClick = { screen = option },
                        icon = { Icon(option.icon, contentDescription = option.label) },
                        label = { Text(option.label) }
                    )
                }
            }
        }
    ) { innerPadding ->
        when (screen) {
            Screen.ENTRY -> EntryScreen(entryRepository, modifier = Modifier.padding(innerPadding))
            Screen.CALENDAR -> CalendarScreen(entryRepository, modifier = Modifier.padding(innerPadding))
            Screen.CHAT -> ChatScreen(ragRetriever, getGemmaInferenceEngine, modifier = Modifier.padding(innerPadding))
        }
    }
}

// Large enough for decades of text entries; stops a wrong (huge) file from
// being read into memory.
private const val MAX_BACKUP_BYTES = 50L * 1024 * 1024

private suspend fun exportBackup(context: Context, repository: EntryRepository, uri: Uri) {
    val message = try {
        val json = repository.exportBackup()
        withContext(Dispatchers.IO) {
            context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(json.toByteArray()) }
        }
        "Backup saved"
    } catch (e: Exception) {
        "Export failed: ${e.message}"
    }
    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
}

private suspend fun importBackup(context: Context, repository: EntryRepository, uri: Uri) {
    val message = try {
        val json = withContext(Dispatchers.IO) {
            context.contentResolver.openInputStream(uri)!!.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    require(out.size() + n <= MAX_BACKUP_BYTES) { "file is larger than 50 MB" }
                    out.write(buffer, 0, n)
                }
                out.toString(Charsets.UTF_8.name())
            }
        }
        val result = repository.importBackup(json)
        "Imported ${result.added} entries" +
            if (result.skippedDuplicates > 0) " (${result.skippedDuplicates} already there)" else ""
    } catch (e: Exception) {
        "Import failed: ${e.message}"
    }
    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
}
