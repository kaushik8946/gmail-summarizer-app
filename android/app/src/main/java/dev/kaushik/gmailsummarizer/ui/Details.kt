package dev.kaushik.gmailsummarizer.ui

import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.core.net.toUri

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import dev.kaushik.gmailsummarizer.core.model.*

@Composable fun RunDetail(vm: AppViewModel, state: AppState, id: String, nav: NavHostController) {
    val row = state.runs.firstOrNull { it.id == id }
    var content by remember(id) { mutableStateOf(SavedContentState<DigestPayload>(loading = true)) }
    var reload by remember(id) { mutableIntStateOf(0) }
    val digest = content.value
    var confirm by remember { mutableStateOf<String?>(null) }
    var exportHtml by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) vm.exportDigest(context.applicationContext, uri, id, exportHtml)
    }
    val htmlExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/html")) { uri ->
        if (uri != null) vm.exportDigest(context.applicationContext, uri, id, true)
    }
    LaunchedEffect(id, row?.stage, row?.updated, reload) {
        content = SavedContentState(loading = true)
        content = loadSavedContent(id) { vm.loadDigest(id) }
    }
    val sendable = row != null && digest != null && row.stage in setOf(Stage.PreviewReady.name, Stage.ReadyToSend.name, Stage.NeedsAttention.name, Stage.Failed.name, Stage.Cancelled.name)
    Page("Digest", nav, bottomBar = if (sendable) { { ActionBar("Send this digest") { confirm = "send" } } } else null) {
        if (row == null) { EmptyState(Icons.Outlined.SearchOff, "Run not found", "This run is no longer available."); return@Page }
        val account = state.accounts.firstOrNull { it.id == row.accountId }
        val running = Stage.valueOf(row.stage) !in terminalStages
        val tone = stageTone(row.stage)
        SectionCard(tone = if (tone == Tone.Neutral) Tone.Neutral else tone) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(stageIcon(row.stage), null, tint = toneAccent(tone))
                Column(Modifier.weight(1f)) {
                    Text(stageLabel(row.stage), style = MaterialTheme.typography.titleMedium)
                    Text("${account?.email.orEmpty()} · ${friendlyStamp(row.created)}", style = MaterialTheme.typography.bodySmall)
                }
            }
            if (running) StageProgress(row.stage)
            if (row.status.isNotBlank()) Text(row.status, style = MaterialTheme.typography.bodyMedium)
            if (running) TextButton(onClick = { vm.cancel(id) }, contentPadding = PaddingValues(horizontal = 0.dp)) { Text("Cancel run") }
        }
        content.error?.let { error ->
            SectionCard(tone = Tone.Error, title = "Couldn't load this digest", icon = Icons.Outlined.ErrorOutline) {
                Text(error.message, style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = { reload++ }) { Text("Retry") }
            }
        }
        if (content.loading && digest == null && !running) Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.semantics { contentDescription = "Loading" }) }
        if (!content.loading && content.error == null && digest == null && row.stage in setOf(Stage.PreviewReady.name, Stage.ReadyToSend.name, Stage.Sending.name, Stage.Sent.name, Stage.DeliveryUncertain.name)) {
            Hint("No saved digest is available for this run.")
        }
        val saved = digest
        if (row.stage == Stage.DeliveryUncertain.name) {
            SectionCard(tone = Tone.Neutral, title = "Check whether it was delivered", icon = Icons.Outlined.WarningAmber) {
                Text("Gmail may have accepted this email. Covered messages are held back from new digests. Search Sent mail for the Message-ID below; not finding it doesn't prove it wasn't delivered.", style = MaterialTheme.typography.bodyMedium)
                saved?.let { Text(it.mimeId, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)) }
                Button(onClick = { vm.reconcile(id) }, modifier = Modifier.fillMaxWidth()) { Text("Recheck Sent mail (read-only)") }
                OutlinedButton(onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, "https://mail.google.com/mail/u/0/#sent".toUri())) }, modifier = Modifier.fillMaxWidth()) { Text("Open Gmail Sent mail") }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { confirm = "mark" }) { Text("Mark as sent") }
                    TextButton(onClick = { confirm = "resend" }) { Text("Send again…") }
                }
            }
        } else if (saved == null && !running && !content.loading && content.error == null && row.stage in setOf(Stage.NeedsAttention.name, Stage.Failed.name, Stage.Cancelled.name)) {
            SecondaryButton("Resume processing · may use LLM tokens", Icons.Outlined.Refresh) { vm.resume(id) }
        }
        if (saved != null) DigestBody(saved, account, nav, onExportText = { exportHtml = false; export.launch("gmail-digest.txt") }, onExportHtml = { htmlExport.launch("gmail-digest.html") })
    }
    when (confirm) {
        "send" -> Confirm("Send saved digest?", "From ${digest?.snapshot?.account?.email}\nTo ${digest?.snapshot?.account?.recipient}\n\nUses the saved result without another LLM call. Coverage and account status are checked before sending.", "Send", { confirm = null }) { vm.resume(id) }
        "mark" -> Confirm("Mark as sent?", "Only do this after confirming the message was delivered. Every covered email is recorded as processed.", "Mark as sent", { confirm = null }) { vm.markSent(id) }
        "resend" -> Confirm("Send again? It may duplicate.", "The first submission may have succeeded. This authorizes a second SMTP attempt using the saved digest.", "Send again", { confirm = null }) { vm.resendUncertain(id) }
    }
}

@Composable private fun DigestBody(saved: DigestPayload, account: Account?, nav: NavHostController, onExportText: () -> Unit, onExportHtml: () -> Unit) {
    val sources = saved.source.associateBy { it.id }
    val actions = saved.summary.emails.filter { it.action_required }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        StatusChip("${saved.source.size} emails", Tone.Primary)
        if (actions.isNotEmpty()) StatusChip("${actions.size} to act on", Tone.Warning)
        StatusChip("Last ${saved.snapshot.processing.hours}h", Tone.Neutral)
    }
    SectionCard(title = "Overview", icon = Icons.Outlined.AutoAwesome) {
        Text(saved.summary.overview, style = MaterialTheme.typography.bodyLarge)
    }
    if (saved.summary.highlights.isNotEmpty()) SectionCard(title = "Highlights", icon = Icons.Outlined.Star) { Bullets(saved.summary.highlights) }
    val actionList = dev.kaushik.gmailsummarizer.core.digest.actionLines(saved.summary, saved.source)
    if (actionList.isNotEmpty()) SectionCard(tone = Tone.Warning, title = "Action required", icon = Icons.Outlined.TaskAlt) { Bullets(actionList) }
    val attention = dev.kaushik.gmailsummarizer.core.digest.attention(saved.issues, saved.source)
    if (attention.problems.isNotEmpty()) SectionCard(tone = Tone.Error, title = "Needs attention", icon = Icons.Outlined.ErrorOutline) {
        Bullets(attention.problems)
        if (attention.summaryGaps) Text("Missing model summaries count as processed after sending. Use explicit reprocessing if needed.", style = MaterialTheme.typography.bodySmall)
        // Point straight at the fix. An account with a profile goes to that profile; otherwise create one.
        val profile = account?.passwordProfileId
        when {
            attention.needsPasswordProfile && account != null -> FilledTonalButton(onClick = { nav.navigate(if (profile != null) "password/$profile" else "password/new?assign=${account.id}") }) {
                Icon(Icons.Outlined.Key, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(if (profile != null) "Edit password profile" else "Add a password profile")
            }
            attention.passwordsFailed && profile != null -> FilledTonalButton(onClick = { nav.navigate("password/$profile") }) {
                Icon(Icons.Outlined.Key, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Check password profile")
            }
        }
        if (attention.needsPasswordProfile && account != null && profile == null) Text("Saving the new profile assigns it to this account. Run the digest again to read the attachment.", style = MaterialTheme.typography.bodySmall)
    }
    attention.notice?.let { notice ->
        Surface(onClick = { nav.navigate(if (account?.overrides != null) "account/${account.id}" else "processing") }, shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Info, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(notice, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Adjust", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
    (saved.snapshot.processing.categories.map { it.name } + "Uncategorized").distinct().forEach { category ->
        val entries = saved.summary.emails.filter { it.category == category }.sortedByDescending { it.action_required }
        if (entries.isEmpty()) return@forEach
        val compact = saved.snapshot.processing.categories.firstOrNull { it.name == category }?.compact == true
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(category, style = MaterialTheme.typography.titleLarge)
            StatusChip("${entries.size}", Tone.Neutral)
        }
        entries.forEach { item -> EmailCard(item, sources[item.id], compact) }
    }
    SectionCard(title = "Details", icon = Icons.Outlined.Info) {
        KeyValue("From", saved.snapshot.account.email)
        KeyValue("To", saved.snapshot.account.recipient)
        KeyValue("Window", "Last ${saved.snapshot.processing.hours} hours")
        KeyValue("Cutoff", stamp(saved.snapshot.windowEnd))
        KeyValue("Model", saved.snapshot.llm.model)
        KeyValue("Tokens", "${"%,d".format(saved.summary.inputTokens)} in · ${"%,d".format(saved.summary.outputTokens)} out")
        KeyValue("Prompt", saved.promptHash.take(12))
        if (account != null && account.recipient != saved.snapshot.account.recipient) Text("The account recipient has changed. This saved digest still goes to the recipient shown above.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
    SectionLabel("Export")
    Hint("Exports contain email summaries. Choose a trusted destination.")
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(onClick = onExportText, modifier = Modifier.weight(1f)) { Icon(Icons.Outlined.Description, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Text") }
        OutlinedButton(onClick = onExportHtml, modifier = Modifier.weight(1f)) { Icon(Icons.Outlined.Code, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("HTML") }
    }
}

@Composable private fun EmailCard(item: SummaryEntry, source: ParsedMail?, compact: Boolean) {
    var expanded by remember(item.id) { mutableStateOf(false) }
    val details = !compact && (item.key_points.isNotEmpty() || item.amounts.isNotEmpty() || item.deadlines.isNotEmpty())
    Surface(onClick = { expanded = !expanded }, enabled = details, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (item.action_required) StatusChip("Action required", Tone.Warning)
            Text(source?.subject.orEmpty().ifBlank { "(no subject)" }, style = MaterialTheme.typography.titleSmall)
            Hint(source?.sender.orEmpty(), maxLines = 1)
            Text(item.summary, style = MaterialTheme.typography.bodyMedium)
            if (details && expanded) {
                if (item.key_points.isNotEmpty()) Bullets(item.key_points.take(4))
                if (item.amounts.isNotEmpty()) Fact(Icons.Outlined.Payments, item.amounts.joinToString(" · "))
                if (item.deadlines.isNotEmpty()) Fact(Icons.Outlined.Event, item.deadlines.joinToString(" · "))
            }
            if (details) Text(if (expanded) "Show less" else "Show details", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable private fun Fact(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(icon, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable fun Privacy(vm: AppViewModel, state: AppState, nav: NavHostController) {
    var draft by remember(state.preferences) { mutableStateOf(state.preferences) }
    var reset by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    FormPage("Appearance & privacy", nav, draft != state.preferences, { vm.action { vm.preferences.save(draft); vm.notice("Appearance and privacy settings saved."); nav.popBackStack() } }) {
        SectionLabel("Appearance")
        SectionCard {
            Text("Theme", style = MaterialTheme.typography.titleSmall)
            val themes = listOf("System", "Light", "Dark")
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                themes.forEachIndexed { index, option ->
                    SegmentedButton(selected = draft.theme == option, onClick = { draft = draft.copy(theme = option) }, shape = SegmentedButtonDefaults.itemShape(index, themes.size),
                        icon = { SegmentedButtonDefaults.Icon(draft.theme == option) { Icon(when (option) { "Light" -> Icons.Outlined.LightMode; "Dark" -> Icons.Outlined.DarkMode; else -> Icons.Outlined.BrightnessAuto }, null, Modifier.size(18.dp)) } }) { Text(option) }
                }
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) Toggle("Match wallpaper colours", draft.dynamic, "Use Android's dynamic colours instead of the app palette.") { draft = draft.copy(dynamic = it) }
        }
        SectionLabel("History")
        SectionCard {
            Choice("Keep digest history", draft.retention.toString(), listOf("7" to "7 days", "30" to "30 days", "90" to "90 days", "0" to "Until manually deleted")) { draft = draft.copy(retention = it.toInt()) }
            Hint("Retention is separate from processing records. Uncertain deliveries are kept until resolved; processing records stay until reset or the account is removed.")
        }
        SectionLabel("How your data is protected")
        SectionCard {
            InfoRow(Icons.Outlined.Lock, "Encrypted on device", "Credentials, profile fields, the source spool and saved content are encrypted with Android Keystore. Scheduled work can use the key after unlock without a biometric prompt.")
            InfoRow(Icons.Outlined.CloudOff, "No backup or tracking", "Cloud backup and device transfer are off. No analytics, ads or telemetry. IDs, stages and timestamps stay unencrypted.")
            InfoRow(Icons.Outlined.Cloud, "What leaves the phone", "Email bodies and extracted attachment text go to your LLM provider. Decryption stays on this device.")
        }
        if (state.accounts.isNotEmpty()) {
            SectionLabel("Account data")
            state.accounts.forEach { account ->
                SectionCard(title = account.email, icon = Icons.Outlined.AlternateEmail) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(onClick = { reset = account.id to false }, modifier = Modifier.weight(1f)) { Text("Erase history") }
                        OutlinedButton(onClick = { reset = account.id to true }, modifier = Modifier.weight(1f), colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Reset records") }
                    }
                }
            }
        }
    }
    reset?.let { (account, dedup) -> Confirm(if (dedup) "Reset processing records?" else "Erase history?", if (dedup) "Previously delivered mail can appear again. This does not remove saved history or unresolved delivery reservations." else "Removes completed digest content. Processing records remain, so those emails will still be skipped. Unresolved delivery is retained.", if (dedup) "Reset records" else "Erase history", { reset = null }) { if (dedup) vm.eraseDedup(account) else vm.eraseHistory(account) } }
}

@Composable fun Diagnostics(vm: AppViewModel, state: AppState, nav: NavHostController) {
    val busy by vm.busy.collectAsStateWithLifecycle()
    val checks by vm.checks.collectAsStateWithLifecycle()
    val context = LocalContext.current
    Page("Diagnostics", nav) {
        SectionCard(title = "Connection tests", icon = Icons.Outlined.NetworkCheck) {
            Hint("Tests the saved read-mail, send-login and LLM settings separately. No test email is sent. Each LLM profile is tested once and may use billable tokens.")
            Button(enabled = !busy && state.accounts.isNotEmpty(), onClick = { vm.testAccounts(state.accounts) }, modifier = Modifier.fillMaxWidth()) { Text(if (busy) "Testing…" else "Test all saved connections") }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().semantics { contentDescription = "Working" })
            checks.forEach { check -> CheckResult(check) }
        }
        SectionCard(title = "Background work", icon = Icons.Outlined.Schedule) {
            Hint("Android can defer jobs during Doze, battery saver, network loss or manufacturer restrictions. Force-stopped apps may need reopening. No exact alarm or permanent foreground service is used.")
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { vm.action { vm.scheduler.reconcileSchedules(); vm.notice("Schedules reconciled with WorkManager.") } }, modifier = Modifier.weight(1f)) { Text("Reconcile") }
                OutlinedButton(onClick = { context.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())) }, modifier = Modifier.weight(1f)) { Text("App settings") }
            }
        }
        SectionCard(title = "Sanitized report", icon = Icons.Outlined.Share) {
            Hint("Contains the app version and status counts only. No addresses, subjects, content, profile values, credentials, prompts or provider errors.")
            OutlinedButton(onClick = {
                val report = "Gmail Summarizer 0.1.0\nAndroid SDK ${android.os.Build.VERSION.SDK_INT}\nAccounts: ${state.accounts.size}\nRuns: ${state.runs.size}\n" + Stage.entries.joinToString("\n") { stage -> "${stage.name}: ${state.runs.count { it.stage == stage.name }}" }
                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, report) }, "Share sanitized diagnostics"))
            }, modifier = Modifier.fillMaxWidth()) { Text("Share report…") }
        }
        BudgetDisclosure()
    }
}

@Composable fun CheckResult(check: ConnectionCheck) {
    val tone = if (check.ok) Tone.Success else Tone.Error
    Surface(shape = MaterialTheme.shapes.medium, color = toneContainer(tone), contentColor = toneContent(tone)) {
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(if (check.ok) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline, null, tint = toneAccent(tone))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("${check.service} · ${if (check.ok) "Connected" else "Failed"}", style = MaterialTheme.typography.titleSmall)
                Text(check.detail, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
