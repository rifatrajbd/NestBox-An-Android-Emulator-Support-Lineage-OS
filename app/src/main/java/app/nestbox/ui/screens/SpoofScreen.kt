package app.nestbox.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import app.nestbox.bridge.Spoof
import app.nestbox.ui.AppViewModel
import app.nestbox.ui.components.BackBar
import app.nestbox.ui.components.CardRows
import app.nestbox.ui.components.ChoiceChip
import app.nestbox.ui.components.InfoRow
import app.nestbox.ui.components.KeyValueRow
import app.nestbox.ui.components.ListCard
import app.nestbox.ui.components.NbIcon
import app.nestbox.ui.components.NbIcons
import app.nestbox.ui.components.NbToggle
import app.nestbox.ui.components.PrimaryButton
import app.nestbox.ui.components.SectionLabel
import app.nestbox.vm.Catalog
import app.nestbox.ui.theme.Nb
import app.nestbox.ui.theme.mono
import app.nestbox.ui.theme.ui

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SpoofScreen(vm: AppViewModel, nav: NavHostController, id: String) {
    val vms by vm.vms.collectAsStateWithLifecycle()
    val v = vms.firstOrNull { it.id == id } ?: return
    val sp by vm.spoofDraft.collectAsStateWithLifecycle()
    val rg = Catalog.region(sp.region)
    val place = Catalog.place(sp.place)
    var editing by remember { mutableStateOf<Spoof.Id?>(null) }
    val edit = { change: (app.nestbox.vm.SpoofProfile) -> app.nestbox.vm.SpoofProfile -> vm.spoofDraft.value = change(vm.spoofDraft.value) }

    Column(
        Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        BackBar(title = "Spoof profile", trailing = v.name) { nav.popBackStack() }
        // Map placeholder (phase 6: real map with long-press to drop a pin)
        Box(
            Modifier.fillMaxWidth().height(190.dp).clip(RoundedCornerShape(Nb.R24)).background(Nb.MapBg)
                .drawBehind {
                    val step = 24.dp.toPx()
                    var y = step - 1f
                    while (y < size.height) { drawLine(Nb.MapLine, Offset(0f, y), Offset(size.width, y), 1.dp.toPx()); y += step }
                    var x = step - 1f
                    while (x < size.width) { drawLine(Nb.MapLine, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx()); x += step }
                },
        ) {
            Box(Modifier.align(Alignment.Center).offset(y = (-20).dp)) { NbIcon(NbIcons.Pin, 40.dp, Nb.Accent) }
            Text(
                place.coords, style = mono(Nb.T11_5, 400, Nb.Text),
                modifier = Modifier.align(Alignment.BottomStart).padding(12.dp).clip(RoundedCornerShape(10.dp))
                    .background(Nb.CoordsChip).padding(horizontal = 10.dp, vertical = 6.dp),
            )
            Text(
                "map · long-press to drop pin", style = mono(Nb.T10_5, 400, Nb.Text4),
                modifier = Modifier.align(Alignment.TopEnd).padding(12.dp),
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionLabel("Location")
            if (Catalog.rom(v.romId).sdk < 31) Text("Needs a machine with Android 12 or later", style = ui(Nb.T12, 400, Nb.Text3))
            else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Catalog.places.forEach { p -> ChoiceChip(p.name, p.name == sp.place) { edit { it.copy(place = p.name) } } }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionLabel("Region · SIM · timezone")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Catalog.regions.forEach { r ->
                    ChoiceChip(r.code, r.code == sp.region, isMono = true, squared = true) { edit { it.copy(region = r.code) } }
                }
            }
            CardRows(listOf("Carrier" to rg.carrier, "MCC / MNC" to rg.mcc, "Timezone" to rg.tz, "Locale" to rg.locale)) { (k, value) ->
                KeyValueRow(k, value, kSize = Nb.T13, vSize = Nb.T12_5)
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionLabel("Device identity")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Catalog.devices.forEach { d -> ChoiceChip(Catalog.deviceLabel(d, Catalog.rom(v.romId).sdk), d == sp.device) { edit { it.copy(device = d) } } }
            }
        }
        ListCard {
            InfoRow(
                NbIcons.Gamepad, "Joystick in floating ball", "Walk the pin while apps are open", iconTint = Nb.Text3,
                padV = 14.dp, onClick = { edit { it.copy(joystick = !it.joystick) } },
            ) { NbToggle(sp.joystick) }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionLabel("Device IDs")
            CardRows(Spoof.Id.entries) { d ->
                Box(Modifier.clickable { editing = d }) { KeyValueRow(d.label, d.shown(v.id, sp), kSize = Nb.T13, vSize = Nb.T12_5) }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ChoiceChip("New random device", false) { edit { Spoof.randomIdentity(it) } }
                ChoiceChip("Defaults", false) { edit { it.copy(serial = null, androidId = null, mac = null, ip = null, device = Catalog.devices[0]) } }
            }
            Text(
                "Tap a value to change it. All of them are made up, none is your phone's. A new device also gives every app in the machine a new ID. Websites still see the phone's own internet address; only a VPN in the machine changes that.",
                style = ui(Nb.T12, 400, Nb.Text3).copy(lineHeight = Nb.T12 * 1.4), modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
        PrimaryButton("Apply to machine") {
            vm.applySpoof(v.id)
            nav.popBackStack()
        }
    }
    editing?.let { d ->
        IdDialog(d, d.parse(d.shown(v.id, sp)).orEmpty(), onDismiss = { editing = null }) { value ->
            edit { d.set(it, value) }
            editing = null
        }
    }
}

@Composable
private fun IdDialog(id: Spoof.Id, current: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf(current) }
    val value = id.parse(text)
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(Nb.R24)).background(Nb.Surface).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(id.label, style = ui(Nb.T16, 600))
            BasicTextField(
                text, { text = it.take(24) }, singleLine = true, textStyle = mono(Nb.T14, 400, Nb.Text), cursorBrush = SolidColor(Nb.Accent),
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(Nb.R12)).background(Nb.Surface3).padding(horizontal = 14.dp, vertical = 14.dp),
            )
            Text(id.hint, style = ui(Nb.T12, 400, if (value == null) Nb.Text else Nb.Text3))
            ChoiceChip("Random", false) { text = id.random() }
            PrimaryButton("Save") { value?.let(onSave) }
        }
    }
}
