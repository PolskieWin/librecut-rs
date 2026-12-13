package org.libre.cut

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import org.libre.cut.engine.BackendPreference
import org.libre.cut.engine.GpuDriverProbe
import org.libre.cut.engine.GpuSelectionResult
import org.libre.cut.engine.GraphicsBackend
import org.libre.cut.engine.ProjectSummary
import org.libre.cut.ui.editor.EditorScreen
import org.libre.cut.ui.hub.HubScreen
import org.libre.cut.ui.settings.DriverSettingsSheet
import org.libre.cut.ui.theme.LibreCutExpressiveTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val app = application as LibreCutApp

        setContent {
            val scope = rememberCoroutineScope()
            var useDynamicColor by rememberSaveable { mutableStateOf(false) }
            var activeProjectId by rememberSaveable { mutableStateOf<String?>(null) }
            var activeProjectPath by rememberSaveable { mutableStateOf<String?>(null) }
            var projects by remember { mutableStateOf<List<ProjectSummary>>(emptyList()) }

            var backendPref by remember { mutableStateOf(GpuDriverProbe.loadPreference(this)) }
            var gpuSelection by remember { mutableStateOf<GpuSelectionResult?>(null) }
            var showDriverSheet by remember { mutableStateOf(false) }

            fun reloadProjects() {
                scope.launch {
                    projects = app.projectRepository.listProjects()
                }
            }

            fun runGpuProbe(forceRefresh: Boolean = false) {
                scope.launch {
                    gpuSelection = GpuDriverProbe.probeAndSelect(this@MainActivity, forceRefresh = forceRefresh)
                }
            }

            LaunchedEffect(Unit) {
                reloadProjects()
                runGpuProbe()
            }

            LibreCutExpressiveTheme(useDynamicColor = useDynamicColor) {
                val openId = activeProjectId
                val openPath = activeProjectPath
                if (openId != null && openPath != null) {
                    EditorScreen(
                        projectId = openId,
                        projectFilePath = openPath,
                        gpuSelection = gpuSelection,
                        onBack = {
                            activeProjectId = null
                            activeProjectPath = null
                            reloadProjects()
                        },
                        onOpenDriverSettings = { showDriverSheet = true },
                    )
                } else {
                    HubScreen(
                        projects = projects,
                        gpuSelection = gpuSelection,
                        activeBackend = gpuSelection?.selectedBackend ?: GraphicsBackend.CPU_FALLBACK,
                        onCreateProject = { name, aspect ->
                            scope.launch {
                                val created = app.projectRepository.createNewProject(name, aspect)
                                reloadProjects()
                                activeProjectId = created.id
                                activeProjectPath = created.filePath
                            }
                        },
                        onOpenProject = { proj ->
                            activeProjectId = proj.id
                            activeProjectPath = proj.filePath
                        },
                        onRenameProject = { id, newName ->
                            scope.launch {
                                app.projectRepository.renameProject(id, newName)
                                reloadProjects()
                            }
                        },
                        onDuplicateProject = { id ->
                            scope.launch {
                                app.projectRepository.duplicateProject(id)
                                reloadProjects()
                            }
                        },
                        onDeleteProject = { id ->
                            scope.launch {
                                app.projectRepository.deleteProject(id)
                                reloadProjects()
                            }
                        },
                        onOpenDriverSettings = { showDriverSheet = true },
                    )
                }

                if (showDriverSheet) {
                    DriverSettingsSheet(
                        selection = gpuSelection,
                        activeBackend = gpuSelection?.selectedBackend ?: GraphicsBackend.CPU_FALLBACK,
                        preference = backendPref,
                        useDynamicColor = useDynamicColor,
                        onSelectPreference = { nextPref: BackendPreference ->
                            backendPref = nextPref
                            GpuDriverProbe.savePreference(this@MainActivity, nextPref)
                            runGpuProbe(forceRefresh = true)
                        },
                        onToggleDynamicColor = { useDynamicColor = it },
                        onReprobe = { runGpuProbe(forceRefresh = true) },
                        onDismiss = { showDriverSheet = false },
                    )
                }
            }
        }
    }
}
