package com.mizan.sreebnews

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/** v1.28 Settings rows: idle fullscreen, quality default, weather
 *  primary unit (both always shown), add source by ID/@handle/URL. */
@Composable
internal fun SettingsV128(prefs: UserPrefs, onSave: () -> Unit) {
    var idle by remember { mutableIntStateOf(prefs.idleFullscreenSec) }
    var quality by remember { mutableStateOf(prefs.defaultQuality) }
    var primaryF by remember { mutableStateOf(prefs.weatherPrimaryF) }
    Column {
        SectionHeading("Idle full screen", Modifier.padding(top = 10.dp, bottom = 2.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            V128.idleOptions.forEach { (sec, label) ->
                FanousButton(label, cinematic = true,
                    focusName = "settings-idle-$sec", selected = idle == sec) {
                    idle = sec; prefs.idleFullscreenSec = sec; onSave()
                }
            }
        }
        Text("No remote input while watching → full screen. " +
            "Back returns; other keys work in full screen. " +
            "Hold Up anywhere on Home for full screen.",
            color = C01.TextSecondary, fontSize = 13.sp,
            modifier = Modifier.padding(top = 6.dp))

        SectionHeading("Default video quality",
            Modifier.padding(top = 14.dp, bottom = 2.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            V128.qualityOptions.forEach { (code, label) ->
                FanousButton(label, cinematic = true,
                    focusName = "settings-quality-$code",
                    selected = quality == code) {
                    quality = code; prefs.defaultQuality = code; onSave()
                }
            }
        }
        Text("Requested from YouTube; the player may choose otherwise. " +
            "The badge in the player shows the actual quality.",
            color = C01.TextSecondary, fontSize = 13.sp,
            modifier = Modifier.padding(top = 6.dp))

        SectionHeading("Weather units", Modifier.padding(top = 14.dp, bottom = 2.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FanousButton("°F first", cinematic = true,
                focusName = "settings-weather-f", selected = primaryF) {
                primaryF = true; prefs.weatherPrimaryF = true; onSave()
            }
            FanousButton("°C first", cinematic = true,
                focusName = "settings-weather-c", selected = !primaryF) {
                primaryF = false; prefs.weatherPrimaryF = false; onSave()
            }
        }
        Text("Both °F and °C always shown together.",
            color = C01.TextSecondary, fontSize = 13.sp,
            modifier = Modifier.padding(top = 6.dp))

        AddSourceSection(prefs, onSave)
    }
}

@Composable
private fun AddSourceSection(prefs: UserPrefs, onSave: () -> Unit) {
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var resolved by remember { mutableStateOf<Repository.ResolvedChannel?>(null) }
    var level by remember { mutableStateOf(Level.WORLD) }
    var language by remember { mutableStateOf(prefs.languages.firstOrNull() ?: "en") }
    var customVersion by remember { mutableIntStateOf(0) }

    SectionHeading("Add source", Modifier.padding(top = 14.dp, bottom = 2.dp))
    Text("YouTube channel ID (UC…), @handle, or channel URL. " +
        "No API key needed.",
        color = C01.TextSecondary, fontSize = 13.sp)
    Row(Modifier.fillMaxWidth().padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
            value = input, onValueChange = { input = it; resolved = null },
            placeholder = { Text("@channel or UC…", color = C01.TextSecondary) },
            singleLine = true, shape = RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = C01.TextPrimary,
                unfocusedTextColor = C01.TextPrimary,
                focusedBorderColor = C01.FocusRing,
                unfocusedBorderColor = C01.PillBorder,
                cursorColor = C01.TextPrimary,
                focusedContainerColor = C01.Card,
                unfocusedContainerColor = C01.Card,
            ),
            modifier = Modifier.weight(1f),
        )
        FanousButton(if (busy) "Checking…" else "Check channel",
            cinematic = true, focusName = "settings-source-check") {
            if (!busy) {
                busy = true; status = ""; resolved = null
                scope.launch {
                    val result = Repository.resolveChannel(input)
                    busy = false
                    result.onSuccess { ch ->
                        val dup = V128.allSources(prefs)
                            .any { it.channelId == ch.channelId }
                        if (dup) status = "${ch.name} is already a source."
                        else { resolved = ch; status = "" }
                    }.onFailure {
                        status = it.message ?: "Could not add that channel."
                    }
                }
            }
        }
    }
    if (status.isNotBlank()) Text(status, color = C01.TextSecondary,
        fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
    resolved?.let { ch ->
        Row(Modifier.fillMaxWidth().padding(top = 10.dp)
            .clip(RoundedCornerShape(12.dp)).background(C01.Card)
            .border(1.dp, C01.CardBorder, RoundedCornerShape(12.dp))
            .padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (ch.avatar.isNotBlank())
                NetImage(ch.avatar, Modifier.size(48.dp).clip(RoundedCornerShape(24.dp)))
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(ch.name, color = C01.TextPrimary, fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
                Text("${ch.clipCount} videos in feed · latest: ${ch.latestTitle}",
                    color = C01.TextSecondary, fontSize = 12.sp, maxLines = 2,
                    overflow = TextOverflow.Ellipsis)
            }
        }
        Row(Modifier.padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(Level.LOCAL to "Local", Level.NATIONAL to "National",
                Level.WORLD to "World").forEach { (lv, label) ->
                FanousButton(label, cinematic = true,
                    focusName = "settings-source-level-$label",
                    selected = level == lv) { level = lv }
            }
            LanguageNames.keys.forEach { code ->
                FanousButton(code.uppercase(), cinematic = true,
                    focusName = "settings-source-lang-$code",
                    selected = language == code) { language = code }
            }
        }
        Row(Modifier.padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FanousButton("Add ${ch.name}", primary = true, cinematic = true,
                focusName = "settings-source-add") {
                val src = Source(V128.customSourceId(ch.channelId), ch.name,
                    ch.channelId, language, prefs.country, level,
                    if (level == Level.LOCAL) prefs.region else "",
                    listOf(level.name.lowercase()))
                prefs.customSources.removeAll { it.channelId == ch.channelId }
                prefs.customSources.add(src)
                prefs.enabledSources.add(src.id)
                prefs.hiddenSources.remove(src.id)
                prefs.languages.add(language)
                onSave()
                customVersion++
                status = "Added ${ch.name}. Its clips join on next refresh."
                resolved = null; input = ""
            }
            FanousButton("Cancel", cinematic = true,
                focusName = "settings-source-cancel") {
                resolved = null; status = ""
            }
        }
    }
    // Removable custom sources (keyed so removal recomposes).
    key(customVersion) {
        prefs.customSources.forEach { src ->
            Row(Modifier.fillMaxWidth().padding(top = 8.dp)
                .clip(RoundedCornerShape(12.dp)).background(C01.Card)
                .border(1.dp, C01.CardBorder, RoundedCornerShape(12.dp))
                .padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("${src.name}  ·  ${src.level.name.lowercase()}  ·  ${src.language}",
                    color = C01.TextPrimary, fontSize = 15.sp,
                    modifier = Modifier.weight(1f), maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
                FanousButton("Remove", cinematic = true,
                    focusName = "settings-source-remove-${src.id}") {
                    prefs.customSources.removeAll { it.id == src.id }
                    prefs.enabledSources.remove(src.id)
                    onSave(); customVersion++
                    status = "Removed ${src.name}."
                }
            }
        }
    }
}
