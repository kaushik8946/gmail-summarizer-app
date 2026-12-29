@file:OptIn(ExperimentalMaterial3Api::class)
package dev.kaushik.gmailsummarizer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import dev.kaushik.gmailsummarizer.core.model.Stage
import dev.kaushik.gmailsummarizer.ui.theme.statusColors

/** Semantic colour roles. Every colour comes from the theme, so light and dark stay in step. */
enum class Tone { Neutral, Primary, Success, Warning, Error }

@Composable fun toneContainer(tone: Tone): Color = when (tone) {
    Tone.Neutral -> MaterialTheme.colorScheme.surfaceContainerLow
    Tone.Primary -> MaterialTheme.colorScheme.primaryContainer
    Tone.Success -> MaterialTheme.statusColors.successContainer
    Tone.Warning -> MaterialTheme.statusColors.warningContainer
    Tone.Error -> MaterialTheme.colorScheme.errorContainer
}
@Composable fun toneContent(tone: Tone): Color = when (tone) {
    Tone.Neutral -> MaterialTheme.colorScheme.onSurface
    Tone.Primary -> MaterialTheme.colorScheme.onPrimaryContainer
    Tone.Success -> MaterialTheme.statusColors.onSuccessContainer
    Tone.Warning -> MaterialTheme.statusColors.onWarningContainer
    Tone.Error -> MaterialTheme.colorScheme.onErrorContainer
}
@Composable fun toneAccent(tone: Tone): Color = when (tone) {
    Tone.Neutral -> MaterialTheme.colorScheme.onSurfaceVariant
    Tone.Primary -> MaterialTheme.colorScheme.primary
    Tone.Success -> MaterialTheme.statusColors.success
    Tone.Warning -> MaterialTheme.statusColors.warning
    Tone.Error -> MaterialTheme.colorScheme.error
}

fun stageTone(stage: String): Tone = when (stage) {
    Stage.Sent.name -> Tone.Success
    Stage.Failed.name, Stage.DeliveryUncertain.name -> Tone.Error
    Stage.NeedsAttention.name, Stage.RetryScheduled.name -> Tone.Warning
    Stage.Cancelled.name, Stage.NoNewMail.name -> Tone.Neutral
    else -> Tone.Primary
}

private val ContentMaxWidth = 720.dp

/** Scrolling screen with a compact header. [bottomBar] stays pinned above the keyboard. */
@Composable fun Page(
    title: String, nav: NavHostController? = null, subtitle: String? = null,
    onBack: (() -> Unit)? = nav?.let { n -> { n.popBackStack(); Unit } },
    bottomBar: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize().imePadding()) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = ContentMaxWidth).fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp).padding(top = 8.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                PageHeader(title, subtitle, onBack)
                content()
            }
        }
        bottomBar?.invoke()
    }
}

@Composable private fun PageHeader(title: String, subtitle: String?, onBack: (() -> Unit)?) {
    if (onBack != null) {
        Row(Modifier.fillMaxWidth().offset(x = (-12).dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
            Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    } else {
        Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable fun FormPage(title: String, nav: NavHostController, dirty: Boolean, save: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    var discard by remember { mutableStateOf(false) }
    BackHandler(dirty) { discard = true }
    Page(title, onBack = { if (dirty) discard = true else nav.popBackStack() }, bottomBar = { SaveBar(dirty, save) }) { content() }
    if (discard) Confirm("Discard unsaved changes?", "Your edits have not been saved.", "Discard", { discard = false }) { nav.popBackStack() }
}

@Composable private fun SaveBar(enabled: Boolean, save: () -> Unit) = ActionBar("Save changes", enabled, save)

/** Primary action pinned to the bottom of a screen, above the keyboard and navigation bar. */
@Composable fun ActionBar(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 2.dp) {
        Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), contentAlignment = Alignment.Center) {
            Button(onClick = onClick, enabled = enabled, modifier = Modifier.widthIn(max = ContentMaxWidth).fillMaxWidth().height(52.dp)) { Text(label) }
        }
    }
}

@Composable fun PrimaryButton(label: String, icon: ImageVector? = null, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().height(52.dp)) {
        if (icon != null) { Icon(icon, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)) }
        Text(label)
    }
}
@Composable fun SecondaryButton(label: String, icon: ImageVector? = null, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().height(48.dp)) {
        if (icon != null) { Icon(icon, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)) }
        Text(label)
    }
}

/** Rough position of a run in its pipeline, so progress reads as movement rather than a spinner. */
@Composable fun StageProgress(stage: String, modifier: Modifier = Modifier) {
    val target = when (stage) {
        Stage.Queued.name -> 0.05f; Stage.Checking.name -> 0.12f; Stage.Fetching.name -> 0.25f; Stage.Extracting.name -> 0.5f
        Stage.Summarizing.name -> 0.75f; Stage.Rendering.name -> 0.9f; Stage.ReadyToSend.name -> 0.92f; Stage.Sending.name -> 0.96f
        Stage.RetryScheduled.name -> 0.2f; else -> 0.1f
    }
    val progress by androidx.compose.animation.core.animateFloatAsState(target, label = "stage progress")
    LinearProgressIndicator(progress = { progress }, modifier = modifier.fillMaxWidth().height(6.dp).semantics { contentDescription = "Run progress, ${(progress * 100).toInt()} percent" }, strokeCap = androidx.compose.ui.graphics.StrokeCap.Round, drawStopIndicator = {})
}

/** A rounded group of related content. Tinted tones carry meaning (warning, error, success). */
@Composable fun SectionCard(
    modifier: Modifier = Modifier, tone: Tone = Tone.Neutral, title: String? = null, icon: ImageVector? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = toneContainer(tone), contentColor = toneContent(tone),
        border = if (tone == Tone.Neutral) BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant) else null) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (title != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (icon != null) Icon(icon, null, Modifier.size(20.dp), tint = toneAccent(tone))
                Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            }
            content()
        }
    }
}

@Composable fun SectionLabel(text: String) {
    Text(text, Modifier.padding(start = 4.dp, top = 8.dp).semantics { heading() }, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}

@Composable fun Hint(text: String, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE) {
    Text(text, modifier, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

@Composable fun StatusChip(label: String, tone: Tone, modifier: Modifier = Modifier) {
    Surface(modifier, shape = CircleShape, color = if (tone == Tone.Neutral) MaterialTheme.colorScheme.surfaceContainerHighest else toneContainer(tone), contentColor = toneContent(tone)) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(6.dp).background(toneAccent(tone), CircleShape))
            Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
        }
    }
}

@Composable fun Avatar(text: String, size: Dp = 44.dp) {
    Box(Modifier.size(size).clearAndSetSemantics {}.background(MaterialTheme.colorScheme.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
        Text(text.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "?", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
    }
}

@Composable fun KeyValue(label: String, value: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(label, Modifier.width(104.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable fun Bullets(items: List<String>, style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.bodyMedium) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { item ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.padding(top = 9.dp).size(5.dp).background(LocalContentColor.current.copy(alpha = 0.55f), CircleShape))
                Text(item, Modifier.weight(1f), style = style)
            }
        }
    }
}

@Composable fun InfoRow(icon: ImageVector, title: String, body: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(Modifier.size(40.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Hint(body)
        }
    }
}

@Composable fun EmptyState(icon: ImageVector, title: String, body: String, action: (@Composable () -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(vertical = 32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(72.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(title, style = MaterialTheme.typography.titleMedium)
        Hint(body, Modifier.widthIn(max = 320.dp))
        action?.invoke()
    }
}

@Composable fun SettingRow(title: String, detail: String, icon: ImageVector? = null, click: () -> Unit) {
    Surface(onClick = click, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            if (icon != null) Box(Modifier.size(40.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Hint(detail)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable fun Field(label: String, value: String, change: (String) -> Unit, secret: Boolean = false, multiline: Boolean = false, error: String? = null, numeric: Boolean = false, hint: String? = null, enabled: Boolean = true) {
    var reveal by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value, onValueChange = change, label = { Text(label) }, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small, enabled = enabled,
        singleLine = !multiline, minLines = if (multiline) 3 else 1, maxLines = if (multiline) 12 else 1,
        keyboardOptions = if (numeric) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
        visualTransformation = if (secret && !reveal) PasswordVisualTransformation() else VisualTransformation.None,
        isError = error != null, supportingText = (error ?: hint)?.let { { Text(it) } },
        trailingIcon = if (secret) { { TextButton(onClick = { reveal = !reveal }, modifier = Modifier.semantics { contentDescription = (if (reveal) "Hide " else "Show ") + label.lowercase() }) { Text(if (reveal) "Hide" else "Show") } } } else null,
    )
}

@Composable fun Toggle(label: String, value: Boolean, description: String? = null, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value = value, role = Role.Switch, onValueChange = change).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (description != null) Hint(description)
        }
        Switch(checked = value, onCheckedChange = null)
    }
}

@Composable fun Choice(label: String, selected: String, options: List<Pair<String, String>>, change: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Surface(onClick = { open = true }, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small, color = Color.Transparent, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)) {
            Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(options.firstOrNull { it.first == selected }?.second ?: "Choose…", style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Icon(Icons.Default.ArrowDropDown, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (id, title) ->
                DropdownMenuItem(text = { Text(title) }, onClick = { change(id); open = false },
                    trailingIcon = if (id == selected) { { Icon(Icons.Default.Check, null) } } else null)
            }
        }
    }
}

/** Compact filter that opens a menu; highlighted when it differs from [default]. */
@Composable fun DropdownChip(label: String, selected: String, options: List<Pair<String, String>>, default: String, change: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(selected = selected != default, onClick = { open = true }, label = { Text(options.firstOrNull { it.first == selected }?.second ?: label) },
            trailingIcon = { Icon(Icons.Default.ArrowDropDown, null, Modifier.size(18.dp)) })
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (id, title) ->
                DropdownMenuItem(text = { Text(title) }, onClick = { change(id); open = false },
                    trailingIcon = if (id == selected) { { Icon(Icons.Default.Check, null) } } else null)
            }
        }
    }
}

@Composable fun ChipRow(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

@Composable fun Confirm(title: String, text: String, label: String, dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = { Text(text) },
        confirmButton = { TextButton(onClick = { dismiss(); confirm() }) { Text(label) } },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
}
