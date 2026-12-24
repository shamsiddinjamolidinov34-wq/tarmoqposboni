package uz.tarmoqposboni.ui

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.viewmodel.compose.viewModel
import uz.tarmoqposboni.R
import uz.tarmoqposboni.data.AppLocale

enum class Tab(@StringRes val label: Int, val icon: ImageVector) {
    STATUS(R.string.tab_status, Icons.Filled.CheckCircle),
    PLACES(R.string.tab_places, Icons.Filled.Place),
    OPERATORS(R.string.tab_operators, Icons.Filled.Phone),
    SETTINGS(R.string.tab_settings, Icons.Filled.Settings),
}

/** Tablar ichidagi qo'shimcha sahifalar. */
enum class Dest { DIAGNOSE, SERVICES, JOURNAL, TRAFFIC, CODES, DNS, BATTERY, ABOUT }

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLocale.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { AppTheme { Root() } }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Root(vm: AppViewModel = viewModel()) {
    var tab by rememberSaveable { mutableStateOf(Tab.STATUS) }
    var dest by rememberSaveable { mutableStateOf<Dest?>(null) }
    BackHandler(enabled = dest != null || tab != Tab.STATUS) {
        if (dest != null) dest = null else tab = Tab.STATUS
    }
    Scaffold(
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach { item ->
                    NavigationBarItem(
                        selected = tab == item,
                        onClick = {
                            tab = item
                            dest = null
                        },
                        icon = { Icon(item.icon, contentDescription = null) },
                        label = { Text(stringResource(item.label), maxLines = 1) },
                    )
                }
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).consumeWindowInsets(padding).imePadding()) {
            val go: (Dest) -> Unit = { dest = it }
            val back: () -> Unit = { dest = null }
            when (dest) {
                null -> when (tab) {
                    Tab.STATUS -> StatusScreen(vm, go)
                    Tab.PLACES -> PlacesScreen(vm)
                    Tab.OPERATORS -> OperatorsScreen(vm)
                    Tab.SETTINGS -> SettingsScreen(vm, go)
                }
                Dest.DIAGNOSE -> DiagnosePage(vm, back, go)
                Dest.SERVICES -> ServicesPage(vm, back)
                Dest.JOURNAL -> JournalPage(vm, back)
                Dest.TRAFFIC -> TrafficPage(vm, back)
                Dest.CODES -> CodesPage(back)
                Dest.DNS -> DnsPage(vm, back)
                Dest.BATTERY -> BatteryPage(back)
                Dest.ABOUT -> AboutPage(back)
            }
        }
    }
}
