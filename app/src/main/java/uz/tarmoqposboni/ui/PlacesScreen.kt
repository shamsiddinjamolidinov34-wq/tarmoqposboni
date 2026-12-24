package uz.tarmoqposboni.ui

import android.content.Context
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import uz.tarmoqposboni.R
import uz.tarmoqposboni.core.PlaceReading
import uz.tarmoqposboni.core.placesVerdict
import uz.tarmoqposboni.core.rsrpLevel
import uz.tarmoqposboni.core.wifiLevel
import uz.tarmoqposboni.data.Reading
import uz.tarmoqposboni.monitor.Texts

private val ROOMS = listOf(
    R.string.room_living,
    R.string.room_bed,
    R.string.room_kitchen,
    R.string.room_balcony,
    R.string.room_yard,
)

private fun readingLine(c: Context, r: Reading): String {
    val parts = mutableListOf(formatTime(r.at))
    r.dbm?.let { parts += "$it dBm (${Texts.level(c, if (r.wifi) wifiLevel(it) else rsrpLevel(it))})" }
    r.latencyMs?.let { parts += "ping $it ms" }
    r.downMbps?.let { parts += "${it.one()} Mbit/s" }
    if (r.wifi) parts += "Wi-Fi"
    return parts.joinToString(", ")
}

@Composable
fun PlacesScreen(vm: AppViewModel) {
    val context = LocalContext.current
    val readings by vm.readings.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    var name by rememberSaveable { mutableStateOf("") }
    var speed by rememberSaveable { mutableStateOf(false) }
    var consent by remember { mutableStateOf(false) }

    DisposableEffect(Unit) { onDispose { vm.setSearching(false) } }

    if (consent) {
        ConsentDialog(
            onAgree = {
                consent = false
                speed = true
                vm.update { it.copy(speedConsent = true) }
            },
            onDismiss = { consent = false },
        )
    }

    Page(stringResource(R.string.tab_places)) {
        Info(stringResource(R.string.places_intro))
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ROOMS.forEach { id ->
                val room = stringResource(id)
                OutlinedButton(onClick = { name = room }) { Text(room) }
            }
        }
        OutlinedTextField(
            value = name,
            onValueChange = { name = it.take(40) },
            label = { Text(stringResource(R.string.room_name)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        SwitchRow(
            stringResource(R.string.small_speed),
            speed,
            { on -> if (on && !settings.speedConsent) consent = true else speed = on },
            detail = stringResource(R.string.small_speed_detail),
        )
        val busy = vm.measuring
        if (busy != null) {
            Announce(stringResource(R.string.measuring, busy))
            Info(stringResource(R.string.seconds_left, vm.secondsLeft))
        } else {
            BigButton(stringResource(R.string.measure_30), enabled = name.isNotBlank()) {
                vm.setSearching(false)
                vm.measure(name.trim(), speed && settings.speedConsent)
            }
        }
        SecondButton(stringResource(if (vm.searching) R.string.search_stop else R.string.search_start)) {
            vm.setSearching(!vm.searching)
        }
        if (vm.searching) {
            val dbm = vm.searchDbm
            Info(
                if (dbm == null) {
                    stringResource(R.string.search_no_signal)
                } else {
                    val level = if (vm.searchWifi) wifiLevel(dbm) else rsrpLevel(dbm)
                    stringResource(R.string.search_signal, dbm, Texts.level(context, level))
                },
            )
        }

        val verdict = placesVerdict(
            readings.map { PlaceReading(it.place, it.dbm, it.latencyMs, it.downMbps, it.wifi) },
        )
        if (verdict != null) {
            Section(stringResource(R.string.result)) {
                Announce(stringResource(R.string.best_place, verdict.best))
                if (verdict.weak.isNotEmpty()) {
                    Info(stringResource(R.string.weak_places, verdict.weak.joinToString(", ")))
                }
                Info(stringResource(R.string.remeasure))
            }
        }
        readings.groupBy { it.place }.forEach { (place, list) ->
            Section(place) {
                verdict?.scores?.get(place)?.let { Info(stringResource(R.string.score_total, it)) }
                list.take(3).forEach { Info(readingLine(context, it)) }
                TextButton(onClick = { vm.deletePlace(place) }) {
                    Text(stringResource(R.string.delete_place, place))
                }
            }
        }
    }
}
