package dev.valcode.ide

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.valcode.ide.bridge.NativeValCodeCoreClient
import dev.valcode.ide.theme.ValCodeTheme
import dev.valcode.ide.ui.workbench.WorkbenchController
import dev.valcode.ide.ui.workbench.WorkbenchShell

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val controller = WorkbenchController(NativeValCodeCoreClient())
        val initial = controller.initialState()

        setContent {
            var uiState by remember { mutableStateOf(initial) }

            LaunchedEffect(uiState.theme.isDark) {
                if (uiState.theme.isDark) {
                    enableEdgeToEdge(
                        statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
                        navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
                    )
                } else {
                    enableEdgeToEdge(
                        statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
                        navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
                    )
                }
            }

            ValCodeTheme(tokens = uiState.theme) {
                WorkbenchShell(
                    state = uiState,
                    onToggleTheme = { uiState = controller.toggleTheme(uiState) },
                    onSelectActivity = { section ->
                        uiState = controller.selectActivity(uiState, section)
                    },
                    onToggleSidebar = { uiState = controller.toggleSidebar(uiState) },
                    onTogglePanel = { uiState = controller.togglePanel(uiState) },
                    onSelectPanelTab = { tab ->
                        uiState = controller.selectPanelTab(uiState, tab)
                    },
                    onSelectLanguage = { lang ->
                        uiState = controller.selectLanguage(uiState, lang)
                    },
                )
            }
        }
    }
}
