package dev.kaushik.gmailsummarizer.ui

import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.core.net.toUri

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import dev.kaushik.gmailsummarizer.core.attachments.PasswordCandidates
import dev.kaushik.gmailsummarizer.core.llm.*
import dev.kaushik.gmailsummarizer.core.model.*
import java.time.LocalTime
import java.time.ZoneId

@Composable fun AccountEditor(vm: AppViewModel, state: AppState, original: Account?, nav: NavHostController) {
    var draft by remember(original?.id) { mutableStateOf(original ?: Account(email = "")) }
    var password by remember { mutableStateOf("") }
    var delete by remember { mutableStateOf(false) }
    val mailboxes by vm.mailboxes.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val dirty = draft != original || password.isNotEmpty()
    val context = androidx.compose.ui.platform.LocalContext.current
    var alertsOn by remember { mutableStateOf(dev.kaushik.gmailsummarizer.background.Alerts.enabled(context)) }
    val permission = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { alertsOn = dev.kaushik.gmailsummarizer.background.Alerts.enabled(context) }
    fun askNotifications() { if (android.os.Build.VERSION.SDK_INT >= 33 && !alertsOn) permission.launch(android.Manifest.permission.POST_NOTIFICATIONS) }
    FormPage(if (original == null) "Add Gmail account" else "Account settings", nav, dirty, {
        vm.action {
            require(runCatching { LocalTime.parse(draft.schedule.time) }.isSuccess) { "Use a daily time in HH:mm format." }
            require(draft.tabs.isNotEmpty()) { "Choose at least one Gmail tab." }
            require(!draft.schedule.retrySameDay || draft.schedule.retryHours in 1..23) { "Hours between retries must be 1 to 23." }
            require(draft.schedule.zone.isBlank() || runCatching { ZoneId.of(draft.schedule.zone) }.isSuccess) { "Use a valid IANA time zone, for example Asia/Kolkata." }
            val schedule = if (draft.schedule != original?.schedule) draft.schedule.copy(version = newId(), since = if (draft.schedule.enabled && original?.schedule?.enabled != true) System.currentTimeMillis() else draft.schedule.since) else draft.schedule
            vm.saveAccount(draft.copy(recipient = draft.recipient.ifBlank { draft.email }, schedule = schedule), password.takeIf(String::isNotBlank)) { nav.popBackStack() }
        }
    }) {
        if (original == null) SectionCard(tone = Tone.Primary, title = "Sign in with an App Password", icon = Icons.Outlined.Key) {
            Text("Turn on Google two-step verification, then create an App Password. Some managed or Advanced Protection accounts can't use this. Never enter your regular Google password.", style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, "https://support.google.com/accounts/answer/185833".toUri())) }, contentPadding = PaddingValues(horizontal = 0.dp)) {
                Text("How to create an App Password"); Spacer(Modifier.width(6.dp)); Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, Modifier.size(16.dp))
            }
        }
        SectionLabel("Account")
        SectionCard {
            Field("Gmail address", draft.email, { if (original == null) draft = draft.copy(email = it.trim()) },
                error = if (draft.email.isNotBlank() && !validEmail(draft.email)) "Enter a valid Gmail address." else null,
                hint = if (original != null) "To change the address, remove this account and add it again." else null)
            Field("Display name (optional)", draft.name, { draft = draft.copy(name = it) })
            Field(if (original == null) "Google App Password" else "New App Password", password, { password = it }, secret = true, hint = if (original != null) "Leave blank to keep the saved password." else null)
            if (original != null) TextButton(onClick = { vm.action { password = vm.repo.secret(original.credentialRef); vm.notice("Saved App Password loaded. Tap Show to reveal it.") } }, contentPadding = PaddingValues(horizontal = 0.dp)) { Text("Load saved password to reveal") }
            Field("Send digest to", draft.recipient, { draft = draft.copy(recipient = it.trim()) }, error = draft.recipient.takeIf { it.isNotBlank() && !validEmail(it) }?.let { "Enter one valid recipient address." }, hint = "Leave blank to send to the account itself.")
            Toggle("Account enabled", draft.enabled) { draft = draft.copy(enabled = it) }
        }
        SectionLabel("Mail & summaries")
        SectionCard {
            Field("Mailbox", draft.mailbox, { draft = draft.copy(mailbox = it) })
            if (original != null) {
                TextButton(onClick = { vm.listMailboxes(original.id) }, contentPadding = PaddingValues(horizontal = 0.dp)) { Text("List mailboxes from Gmail") }
                if (mailboxes.isNotEmpty()) Choice("Available mailboxes", draft.mailbox, mailboxes.map { it to it }) { draft = draft.copy(mailbox = it) }
            }
            Text("Gmail tabs to include", style = MaterialTheme.typography.titleSmall)
            Hint("Only applies to the INBOX mailbox. Mail Gmail has not sorted into a tab is always included.")
            GmailTab.entries.forEach { tab ->
                Toggle(tab.label, tab in draft.tabs) { on -> draft = draft.copy(tabs = if (on) draft.tabs + tab else draft.tabs - tab) }
            }
            if (draft.tabs.isEmpty()) Text("Choose at least one tab.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            Choice("LLM profile", draft.llmId, listOf("" to "Choose a profile") + state.profiles.map { it.id to "${it.label} · ${it.model}" }) { draft = draft.copy(llmId = it) }
            if (state.profiles.isEmpty()) Hint("Save this account, then add an LLM profile in Settings and pick it here.")
            Choice("Attachment password profile", draft.passwordProfileId ?: "none", listOf("none" to "None") + state.passwords.map { it.id to it.label }) { draft = draft.copy(passwordProfileId = it.takeUnless { v -> v == "none" }) }
        }
        SectionLabel("Daily schedule")
        SectionCard {
            Toggle("Generate and email daily", draft.schedule.enabled, scheduleLabel(draft)) { draft = draft.copy(schedule = draft.schedule.copy(enabled = it)) }
            if (draft.schedule.enabled) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.weight(1f)) { Field("Around (HH:mm)", draft.schedule.time, { draft = draft.copy(schedule = draft.schedule.copy(time = it)) }) }
                    Box(Modifier.weight(1.4f)) { Field("Time zone", draft.schedule.zone, { draft = draft.copy(schedule = draft.schedule.copy(zone = it)) }, hint = "Blank follows device") }
                }
                Toggle("Unmetered network only", draft.schedule.wifiOnly, "Usually Wi-Fi") { draft = draft.copy(schedule = draft.schedule.copy(wifiOnly = it)) }
                Toggle("Only while charging", draft.schedule.charging) { draft = draft.copy(schedule = draft.schedule.copy(charging = it)) }
                HorizontalDivider()
                Text("When a day fails", style = MaterialTheme.typography.titleSmall)
                Hint("A failed day is always saved so it is not lost. These settings choose when it is tried again. With both off, tap Run backlog now on Home.")
                Toggle("Retry on the same day", draft.schedule.retrySameDay, "Tries again every few hours until the next scheduled run.") { draft = draft.copy(schedule = draft.schedule.copy(retrySameDay = it)); if (it) askNotifications() }
                Field("Hours between retries (1–23)", draft.schedule.retryHours.takeIf { it > 0 }?.toString() ?: "", { text -> if (text.all(Char::isDigit) && text.length <= 2) draft = draft.copy(schedule = draft.schedule.copy(retryHours = text.toIntOrNull() ?: 0)) },
                    numeric = true, enabled = draft.schedule.retrySameDay, error = if (draft.schedule.retrySameDay && draft.schedule.retryHours !in 1..23) "Enter 1 to 23." else null)
                Toggle("Retry on the next day", draft.schedule.retryNextDay, "After the next scheduled run, also run the days that failed, one email per day.") { draft = draft.copy(schedule = draft.schedule.copy(retryNextDay = it)); if (it) askNotifications() }
                if (!alertsOn) Hint("Phone alerts are off, so failures will not notify you. Allow notifications for Gmail Summarizer in Android settings.")
            }
            Hint("Android may delay work, and a force-stopped app may need reopening. A 48-hour lookback helps catch up after delays. Pausing the schedule doesn't cancel a running manual job.")
        }
        SectionLabel("Processing")
        SectionCard {
            Toggle("Override global defaults", draft.overrides != null, "Use different limits, exclusions or categories for this account.") { draft = draft.copy(overrides = if (it) state.processing else null) }
            draft.overrides?.let { override ->
                HorizontalDivider()
                ProcessingEditor(override) { value -> draft = draft.copy(overrides = value) }
                Field("Account sender exclusions", override.ignored.joinToString("\n"), { draft = draft.copy(overrides = override.copy(ignored = splitLines(it))) }, multiline = true, hint = "One address per line")
            }
        }
        draft.overrides?.let { override ->
            SectionLabel("Account categories")
            override.categories.forEachIndexed { index, category ->
                key(category.id) {
                    CategoryCard(index, category, override.categories.size,
                        update = { value -> draft = draft.copy(overrides = override.copy(categories = override.categories.toMutableList().apply { set(index, value) })) },
                        move = { delta -> draft = draft.copy(overrides = override.copy(categories = override.categories.toMutableList().apply { add(index + delta, removeAt(index)) })) },
                        remove = { draft = draft.copy(overrides = override.copy(categories = override.categories.filterNot { it.id == category.id })) })
                }
            }
            SecondaryButton("Add category", Icons.Default.Add) { draft = draft.copy(overrides = override.copy(categories = override.categories + Category(name = "", description = ""))) }
        }
        if (original != null) {
            SectionLabel("Connection")
            SectionCard {
                OutlinedButton(enabled = !busy, onClick = { vm.testAccounts(listOf(original)) }, modifier = Modifier.fillMaxWidth()) { Text("Test saved account") }
                Hint("Checks read and send sign-in without sending an email.")
                ConnectionResults(vm, owner = original.id)
            }
            DangerButton("Remove account") { delete = true }
        }
    }
    if (delete && original != null) Confirm("Remove ${original.email}?", "Cancels future work and removes credentials, history and processing records for this account. An email already accepted by Gmail can't be recalled. Resolve uncertain deliveries first. Shared profiles remain.", "Remove", { delete = false }) { vm.removeAccount(original) { nav.popBackStack() } }
}

@Composable fun DangerButton(label: String, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = Modifier.fillMaxWidth().height(48.dp), colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f))) {
        Icon(Icons.Outlined.Delete, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(label)
    }
}

@Composable fun ProfileEditor(vm: AppViewModel, original: LlmProfile?, nav: NavHostController) {
    var draft by remember(original?.id) { mutableStateOf(original ?: LlmProfile()) }
    var key by remember { mutableStateOf("") }
    var delete by remember { mutableStateOf(false) }
    val busy by vm.busy.collectAsStateWithLifecycle()
    var testedDraft by remember(original?.id) { mutableStateOf<LlmProfile?>(null) }
    var keyChangedSinceTest by remember(original?.id) { mutableStateOf(false) }
    FormPage(if (original == null) "Add LLM profile" else "LLM profile", nav, draft.copy(testedFingerprint = null) != original?.copy(testedFingerprint = null) || key.isNotBlank(), { vm.saveProfile(draft, key.takeIf(String::isNotBlank)) { nav.popBackStack() } }) {
        SectionLabel("Endpoint")
        SectionCard {
            Field("Profile name", draft.label, { draft = draft.copy(label = it) })
            val endpoint = runCatching { messagesEndpoint(draft.baseUrl).toString() }
            Field("HTTPS base URL", draft.baseUrl, { draft = draft.copy(baseUrl = it.trim()) }, error = endpoint.exceptionOrNull()?.let { "Enter an HTTPS URL without credentials or query parameters." }, hint = endpoint.getOrNull()?.let { "Requests go to $it" })
            Field("Model ID", draft.model, { draft = draft.copy(model = it.trim()) }, hint = "Availability depends on your gateway. Test before use.")
            Field(if (original == null) "API key" else "New API key", key, { key = it; keyChangedSinceTest = true }, secret = true, hint = if (original != null) "Leave blank to keep the saved key." else "Sent only in the x-api-key header.")
            if (original != null) TextButton(onClick = { vm.action { key = vm.repo.secret(original.keyRef); keyChangedSinceTest = true; vm.notice("Saved API key loaded. Tap Show to reveal it.") } }, contentPadding = PaddingValues(horizontal = 0.dp)) { Text("Load saved key to reveal") }
        }
        SectionLabel("Request")
        SectionCard {
            Field("API version", draft.apiVersion, { draft = draft.copy(apiVersion = it) })
            NumberField("Maximum output tokens", draft.maxTokens) { draft = draft.copy(maxTokens = it) }
            Choice("Effort", draft.effort ?: "none", listOf("none" to "Not set") + listOf("low", "medium", "high", "xhigh", "max").map { it to it.replaceFirstChar(Char::uppercase) }) { draft = draft.copy(effort = it.takeUnless { e -> e == "none" }) }
        }
        SectionCard(tone = Tone.Primary, title = "Test connection", icon = Icons.Outlined.NetworkCheck) {
            Text("Tests the values shown here without saving them. A blank key uses the saved one. Tests and previews can incur charges.", style = MaterialTheme.typography.bodyMedium)
            Button(enabled = !busy, onClick = { testedDraft = draft; keyChangedSinceTest = false; vm.testProfile(draft, key.takeIf(String::isNotBlank)) }, modifier = Modifier.fillMaxWidth()) { Text(if (busy) "Testing…" else "Test connection") }
            if (testedDraft != null && (testedDraft != draft || keyChangedSinceTest)) Text("Settings changed since the last test.", style = MaterialTheme.typography.bodySmall)
            ConnectionResults(vm, owner = draft.id, showResults = testedDraft == draft && !keyChangedSinceTest)
        }
        Hint("Email and extracted attachment text are sent to this service.")
        if (original != null) DangerButton("Delete profile") { delete = true }
    }
    if (delete && original != null) Confirm("Delete LLM profile?", "Unassign it from every account first.", "Delete", { delete = false }) { vm.deleteProfile(original.id, false) { nav.popBackStack() } }
}

@Composable fun NumberField(label: String, value: Int, change: (Int) -> Unit) {
    Field(label, if (value == 0) "" else value.toString(), { text -> if (text.all(Char::isDigit) && text.length <= 10) change(text.toIntOrNull() ?: 0) }, numeric = true, error = if (value <= 0) "Enter a positive number." else null)
}

@Composable fun CapField(label: String, value: Int?, default: Int, unit: String, change: (Int?) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Toggle(label, value != null, if (value == null) "No limit" else null) { change(if (it) default else null) }
        if (value != null) Field("$label ($unit)", value.toString(), { text -> if (text.all(Char::isDigit) && text.length <= 10) change(text.toIntOrNull() ?: 0) }, numeric = true, error = if (value <= 0) "Enter a positive number." else null)
    }
}

@Composable fun ProcessingEditor(value: Processing, change: (Processing) -> Unit) {
    NumberField("Lookback (hours)", value.hours) { change(value.copy(hours = it)) }
    CapField("Limit emails per run", value.maxEmails, 50, "emails") { change(value.copy(maxEmails = it)) }
    CapField("Trim email bodies", value.bodyChars, 3000, "characters") { change(value.copy(bodyChars = it)) }
    CapField("Trim attachment text", value.attachmentChars, 2000, "characters") { change(value.copy(attachmentChars = it)) }
    CapField("Skip large attachments", value.attachmentMb, 10, "MiB") { change(value.copy(attachmentMb = it)) }
}

@Composable fun BudgetDisclosure() {
    var open by remember { mutableStateOf(false) }
    Surface(onClick = { open = !open }, shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Outlined.Shield, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Device safety limits", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                Text(if (open) "Hide" else "Show", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
            if (open) {
                Hint("Turning a limit off removes your preference, but these always apply: 25 MiB per attachment, 50 MiB admitted per run, 50 MiB expanded per archive and 100 MiB per run, 10 files per archive, 100 inspected archive files, ZIP nesting below depth 2, 100 password candidates within 15 seconds, PDFs up to 100 pages, and 30-second extraction checks. A run stores at most 4 million characters of source text and scans at most 10,000 candidates. Anything skipped appears in Needs attention.")
                Hint("Blocking library operations can outlast cooperative deadline checks. Protected Office files and mixed-encryption archives still need Android fixture validation before full compatibility can be claimed.")
            }
        }
    }
}

@Composable private fun CategoryCard(index: Int, category: Category, count: Int, update: (Category) -> Unit, move: (Int) -> Unit, remove: () -> Unit) {
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${index + 1}", Modifier.padding(end = 12.dp), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            Text(category.name.ifBlank { "New category" }, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            IconButton(enabled = index > 0, onClick = { move(-1) }) { Icon(Icons.Outlined.ArrowUpward, "Move up") }
            IconButton(enabled = index < count - 1, onClick = { move(1) }) { Icon(Icons.Outlined.ArrowDownward, "Move down") }
            IconButton(enabled = count > 1, onClick = remove) { Icon(Icons.Outlined.Delete, "Delete category") }
        }
        Field("Name", category.name, { update(category.copy(name = it)) })
        Field("Description", category.description, { update(category.copy(description = it)) }, multiline = true, hint = "Tells the model which emails belong here.")
        Toggle("Compact display", category.compact, "Show one line per email, without key points.") { update(category.copy(compact = it)) }
    }
}

@Composable fun CategoriesEditor(vm: AppViewModel, processing: Processing, nav: NavHostController) {
    var categories by remember { mutableStateOf(processing.categories) }
    FormPage("Categories", nav, categories != processing.categories, { vm.saveProcessing(processing.copy(categories = categories)) { nav.popBackStack() } }) {
        Hint("Digests are grouped in this order. Names must be unique (ignoring case). Emails that need action come first in each category.")
        categories.forEachIndexed { index, category ->
            key(category.id) {
                CategoryCard(index, category, categories.size,
                    update = { value -> categories = categories.toMutableList().apply { set(index, value) } },
                    move = { delta -> categories = categories.toMutableList().apply { add(index + delta, removeAt(index)) } },
                    remove = { categories = categories.filterNot { it.id == category.id } })
            }
        }
        SecondaryButton("Add category", Icons.Default.Add) { categories = categories + Category(name = "", description = "") }
    }
}

@Composable fun PasswordEditor(vm: AppViewModel, original: PasswordProfile?, nav: NavHostController, assignTo: String? = null) {
    var draft by remember(original?.id) { mutableStateOf(original ?: PasswordProfile()) }
    var customKey by remember { mutableStateOf("") }
    var sampleSender by remember { mutableStateOf("") }
    var sampleFilename by remember { mutableStateOf("statement.pdf") }
    var reveal by remember { mutableStateOf(false) }
    var delete by remember { mutableStateOf(false) }
    FormPage(if (original == null) "Add password profile" else "Password profile", nav, draft != original, { vm.savePassword(draft, assignTo) { nav.popBackStack() } }) {
        SectionCard(tone = Tone.Primary, title = "Stays on this device", icon = Icons.Outlined.Lock) {
            Text("Every field is optional and kept as text, so leading zeros are preserved. Nothing here is sent to the LLM.", style = MaterialTheme.typography.bodyMedium)
        }
        Field("Profile name", draft.label, { draft = draft.copy(label = it) })
        if (assignTo != null && original == null) Hint("Saving assigns this profile to the account.")
        SectionLabel("Your details")
        SectionCard {
            val base = listOf("name", "pan", "dob", "mobile", "aadhaar_last4", "account_last4", "customer_id")
            (base + draft.fields.keys).distinct().forEach { name ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { Field(fieldLabel(name), draft.fields[name].orEmpty(), { value ->
                        val fields = draft.fields + (name to value)
                        val added = draft.fields[name].isNullOrBlank() && value.isNotBlank()
                        val templates = if (added) PasswordCandidates.withTemplatesFor(draft.templates, fields.filterValues(String::isNotBlank).keys, name) else draft.templates
                        draft = draft.copy(fields = fields, templates = templates); reveal = false
                    }, secret = true) }
                    if (name !in base) IconButton(onClick = { draft = draft.copy(fields = draft.fields - name, templates = PasswordCandidates.withoutTemplatesFor(draft.templates, name)) }) { Icon(Icons.Outlined.Delete, "Remove $name") }
                }
            }
            if (draft.fields["name"].orEmpty().isNotBlank() && PasswordCandidates.fields(draft)["name4"].isNullOrEmpty()) Text("Name has no usable ASCII letters for name4.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            Hint("Date of birth: DD-MM-YYYY, DD/MM/YYYY, YYYY-MM-DD or DDMMYYYY. Mobile uses its last 10 digits.")
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) { Field("Custom field name", customKey, { customKey = it }) }
                FilledTonalButton(onClick = { if (Regex("[A-Za-z][A-Za-z0-9_]*").matches(customKey)) { draft = draft.copy(fields = draft.fields + (customKey to "")); customKey = "" } else vm.notice("Use letters, digits and underscores; start with a letter.") }) { Text("Add") }
            }
        }
        SectionLabel("Passwords to try")
        SectionCard {
            Field("Literal passwords", draft.literals.joinToString("\n"), { draft = draft.copy(literals = splitLines(it)); reveal = false }, multiline = true, secret = true, hint = "One per line")
            Field("Templates", draft.templates.joinToString("\n"), { draft = draft.copy(templates = splitLines(it)); reveal = false }, multiline = true, hint = "One per line, tried in order. Empty until you fill a field.")
            Hint("Filling a field adds every form of it: as typed, UPPER {PAN}, lower {pan_lower} and Title {pan_title}, each date format of your birth date, and pairings with your other fields. You can edit or remove any line. Templates with missing fields are skipped.")
        }
        SectionLabel("Sender rules")
        Hint("A rule applies when its text appears in the sender or filename (case-insensitive). Matching rules are tried first, then global literals, then global templates.")
        draft.rules.forEachIndexed { index, rule ->
            fun update(value: PasswordRule) { draft = draft.copy(rules = draft.rules.toMutableList().apply { set(index, value) }); reveal = false }
            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Rule ${index + 1}", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    IconButton(enabled = index > 0, onClick = { draft = draft.copy(rules = draft.rules.toMutableList().apply { add(index - 1, removeAt(index)) }) }) { Icon(Icons.Outlined.ArrowUpward, "Move up") }
                    IconButton(enabled = index < draft.rules.lastIndex, onClick = { draft = draft.copy(rules = draft.rules.toMutableList().apply { add(index + 1, removeAt(index)) }) }) { Icon(Icons.Outlined.ArrowDownward, "Move down") }
                    IconButton(onClick = { draft = draft.copy(rules = draft.rules.filterIndexed { i, _ -> i != index }) }) { Icon(Icons.Outlined.Delete, "Remove rule") }
                }
                Field("Matches", rule.match, { update(rule.copy(match = it)) }, hint = "For example zerodha or hdfcbank")
                Field("Literal passwords", rule.literals.joinToString("\n"), { update(rule.copy(literals = splitLines(it))) }, secret = true, multiline = true)
                Field("Templates", rule.templates.joinToString("\n"), { update(rule.copy(templates = splitLines(it))) }, multiline = true)
            }
        }
        SecondaryButton("Add sender rule", Icons.Default.Add) { draft = draft.copy(rules = draft.rules + PasswordRule(match = "")) }
        SectionLabel("Try it")
        SectionCard {
            Field("Sample sender", sampleSender, { sampleSender = it; reveal = false })
            Field("Sample filename", sampleFilename, { sampleFilename = it; reveal = false })
            val candidates = remember(draft, sampleSender, sampleFilename) { PasswordCandidates.generate(draft, sampleSender, sampleFilename) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${candidates.size} candidate${if (candidates.size == 1) "" else "s"} (max ${PasswordCandidates.MAX_CANDIDATES})", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = { reveal = !reveal }) { Text(if (reveal) "Hide" else "Reveal") }
            }
            if (reveal && candidates.isNotEmpty()) Text(candidates.joinToString("\n"), style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace))
            Hint("Generated locally. No network call.")
        }
        if (original != null) DangerButton("Delete password profile") { delete = true }
    }
    if (delete && original != null) Confirm("Delete password profile?", "Unassign it from every account first.", "Delete", { delete = false }) { vm.deleteProfile(original.id, true) { nav.popBackStack() } }
}

private fun fieldLabel(name: String) = when (name) {
    "name" -> "Name"; "pan" -> "PAN"; "dob" -> "Date of birth"; "mobile" -> "Mobile number"
    "aadhaar_last4" -> "Aadhaar (last 4)"; "account_last4" -> "Account (last 4)"; "customer_id" -> "Customer ID"
    else -> name
}

@Composable fun ConnectionResults(vm: AppViewModel, owner: String? = null, showResults: Boolean = true) {
    val checks by vm.checks.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val activeOwner by vm.connectionOwner.collectAsStateWithLifecycle()
    if (activeOwner != owner) return
    if (busy) {
        LinearProgressIndicator(Modifier.fillMaxWidth().semantics { contentDescription = "Working" })
        Text("Testing connection…", style = MaterialTheme.typography.bodyMedium)
    }
    if (showResults) checks.forEach { CheckResult(it) }
}
