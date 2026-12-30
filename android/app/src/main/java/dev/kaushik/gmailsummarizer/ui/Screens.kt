@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package dev.kaushik.gmailsummarizer.ui

import androidx.core.net.toUri
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.kaushik.gmailsummarizer.core.logging.AppLog
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.*
import dev.kaushik.gmailsummarizer.background.nextDaily
import dev.kaushik.gmailsummarizer.background.stuck
import dev.kaushik.gmailsummarizer.core.data.RunRow
import dev.kaushik.gmailsummarizer.core.llm.*
import dev.kaushik.gmailsummarizer.core.model.*
import dev.kaushik.gmailsummarizer.ui.theme.GmailSummarizerTheme
import java.time.*
import java.time.format.DateTimeFormatter

private data class Tab(val route: String, val label: String, val selected: ImageVector, val unselected: ImageVector)
private val tabs = listOf(
    Tab("home", "Home", Icons.Filled.Home, Icons.Outlined.Home),
    Tab("history", "History", Icons.Filled.History, Icons.Outlined.History),
    Tab("settings", "Settings", Icons.Filled.Settings, Icons.Outlined.Settings),
)

@Composable fun SummarizerApp(vm: AppViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val dark = when (state.preferences.theme) { "Light" -> false; "Dark" -> true; else -> androidx.compose.foundation.isSystemInDarkTheme() }
    GmailSummarizerTheme(darkTheme = dark, dynamicColor = state.preferences.dynamic) {
        val context = LocalContext.current.applicationContext
        var toast by remember { mutableStateOf<android.widget.Toast?>(null) }
        LaunchedEffect(vm, context) {
            vm.notices.collect { message ->
                toast?.cancel()
                toast = android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_LONG).also { it.show() }
            }
        }
        DisposableEffect(context) { onDispose { toast?.cancel() } }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            if (state.loading) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.semantics { contentDescription = "Loading" }) }; return@Surface }
            AppShell(vm, state)
        }
    }
}

@Composable private fun AppShell(vm: AppViewModel, state: AppState) {
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route ?: "home"
    var accountFilter by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(route) { AppLog.screen(route) }
    val requested by vm.accountToShow.collectAsStateWithLifecycle()
    LaunchedEffect(requested, state.accounts) {
        val id = requested ?: return@LaunchedEffect
        if (state.accounts.any { it.id == id }) { accountFilter = id; nav.navigate("home") { popUpTo("home") { inclusive = false }; launchSingleTop = true } }
        vm.accountToShow.value = null
    }
    val windowWidthPx = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.width
    val railBreakpointPx = with(androidx.compose.ui.platform.LocalDensity.current) { 840.dp.roundToPx() }
    val wide = windowWidthPx >= railBreakpointPx
    val topLevel = tabs.any { it.route == route }
    fun go(path: String) = nav.navigate(path) { popUpTo("home") { saveState = true }; launchSingleTop = true; restoreState = true }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        bottomBar = {
            if (!wide && topLevel) NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                tabs.forEach { tab ->
                    NavigationBarItem(selected = route == tab.route, onClick = { go(tab.route) },
                        icon = { Icon(if (route == tab.route) tab.selected else tab.unselected, null) }, label = { Text(tab.label) })
                }
            }
        },
    ) { padding ->
        if (state.error != null) {
            val settingsContext = LocalContext.current
            Box(Modifier.padding(padding).padding(20.dp)) {
                SectionCard(tone = Tone.Error, title = "Storage needs attention", icon = Icons.Outlined.ErrorOutline) {
                    Text(state.error)
                    Button(onClick = vm::retryState, modifier = Modifier.fillMaxWidth()) { Text("Retry") }
                    OutlinedButton(
                        onClick = { settingsContext.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${settingsContext.packageName}".toUri())) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Open app settings to clear storage") }
                }
            }
            return@Scaffold
        }
        Row(Modifier.padding(padding).consumeWindowInsets(padding)) {
            if (wide && topLevel) NavigationRail(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                Spacer(Modifier.height(12.dp))
                tabs.forEach { tab ->
                    NavigationRailItem(selected = route == tab.route, onClick = { go(tab.route) },
                        icon = { Icon(if (route == tab.route) tab.selected else tab.unselected, null) }, label = { Text(tab.label) })
                }
            }
            NavHost(nav, startDestination = if (state.preferences.welcomed) "home" else "welcome", modifier = Modifier.weight(1f)) {
                composable("welcome") { Welcome { vm.welcome(); nav.navigate("accounts") { popUpTo("welcome") { inclusive = true } } } }
                composable("home") { Home(vm, state, accountFilter, { accountFilter = it }, nav) }
                composable("history") { History(state, accountFilter, { accountFilter = it }, nav) }
                composable("settings") { SettingsScreen(state, nav) }
                composable("accounts") { AccountsList(state, nav) }
                composable("account/{id}") { back ->
                    val id = back.arguments?.getString("id")!!
                    val account = state.accounts.firstOrNull { it.id == id }
                    if (id == "new" || account != null) AccountEditor(vm, state, account, nav)
                }
                composable("profiles") { ProfilesList(state, nav) }
                composable("profile/{id}") { back -> val id = back.arguments?.getString("id")!!; ProfileEditor(vm, state.profiles.firstOrNull { it.id == id }, nav) }
                composable("passwords") { PasswordsList(state, nav) }
                composable("password/{id}?assign={assign}", arguments = listOf(androidx.navigation.navArgument("assign") { type = androidx.navigation.NavType.StringType; nullable = true; defaultValue = null })) { back ->
                    val id = back.arguments?.getString("id")!!
                    PasswordEditor(vm, state.passwords.firstOrNull { it.id == id }, nav, back.arguments?.getString("assign"))
                }
                composable("processing") {
                    var draft by remember { mutableStateOf(state.processing) }
                    FormPage("Processing defaults", nav, draft != state.processing, { vm.saveProcessing(draft) { nav.popBackStack() } }) {
                        Hint("Applies to every account that doesn't override it. Each run can still override lookback and email limit.")
                        SectionCard { ProcessingEditor(draft) { draft = it } }
                        BudgetDisclosure()
                    }
                }
                composable("categories") { CategoriesEditor(vm, state.processing, nav) }
                composable("ignored") {
                    var lines by remember { mutableStateOf(state.processing.ignored.joinToString("\n")) }
                    FormPage("Ignored senders", nav, lines != state.processing.ignored.joinToString("\n"), { vm.saveProcessing(state.processing.copy(ignored = splitLines(lines).map { it.lowercase() })) { nav.popBackStack() } }) {
                        Hint("Mail from these addresses is skipped. One exact address per line; case is ignored and wildcards are not supported.")
                        Field("Excluded sender addresses", lines, { lines = it }, multiline = true)
                    }
                }
                composable("prompts") {
                    var system by remember { mutableStateOf(state.processing.systemPrompt) }
                    var user by remember { mutableStateOf(state.processing.userPrompt) }
                    FormPage("Prompts", nav, system != state.processing.systemPrompt || user != state.processing.userPrompt, { vm.saveProcessing(state.processing.copy(systemPrompt = system, userPrompt = user)) { nav.popBackStack() } }) {
                        SectionCard(tone = Tone.Warning, title = "Advanced", icon = Icons.Outlined.WarningAmber) {
                            Text("The user prompt must keep the {categories}, {window} and {emails} placeholders. Substitution is one pass; other braces stay literal. Changes affect new runs only.", style = MaterialTheme.typography.bodyMedium)
                        }
                        KeyValue("Version", hash(system + user).take(12))
                        Field("System instructions", system, { system = it }, multiline = true)
                        Field("User instructions", user, { user = it }, multiline = true)
                        TextButton(onClick = { system = DEFAULT_SYSTEM; user = DEFAULT_USER }) { Icon(Icons.Outlined.Restore, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Restore bundled defaults") }
                    }
                }
                composable("privacy") { Privacy(vm, state, nav) }
                composable("diagnostics") { Diagnostics(vm, state, nav) }
                composable("run/{id}") { back -> RunDetail(vm, state, back.arguments?.getString("id")!!, nav) }
            }
        }
    }
}

fun splitLines(value: String) = value.lines().map(String::trim).filter(String::isNotBlank)
fun stamp(time: Long) = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMM, HH:mm"))
fun stageLabel(stage: String) = stage.replace(Regex("([a-z])([A-Z])"), "$1 $2")

/** "Today 09:12", "Yesterday 18:40", or "14 Dec, 09:12". */
fun friendlyStamp(time: Long): String {
    val at = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault())
    val today = LocalDate.now(at.zone)
    val clock = at.format(DateTimeFormatter.ofPattern("HH:mm"))
    return when (at.toLocalDate()) { today -> "Today $clock"; today.minusDays(1) -> "Yesterday $clock"; else -> stamp(time) }
}

@Composable private fun Welcome(start: () -> Unit) {
    Page("", bottomBar = { ActionBar("Set up my accounts", onClick = start) }) {
        Spacer(Modifier.height(24.dp))
        Box(Modifier.size(72.dp).background(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.shapes.large), contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.MarkEmailRead, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Text("Your inbox, made manageable", style = MaterialTheme.typography.headlineLarge)
        Text("A daily digest of your Gmail, built on your own phone.", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        InfoRow(Icons.Outlined.Visibility, "Read-only access", "Mail is read without marking it read. Protected attachments are opened on this device.")
        InfoRow(Icons.Outlined.Cloud, "Your LLM service", "Email bodies and attachment text are sent to the LLM you configure. That can include personal information and may cost API usage.")
        InfoRow(Icons.Outlined.Key, "App Password sign-in", "Needs Google two-step verification and may be unavailable for managed accounts. Your regular Google password is never requested.")
        InfoRow(Icons.Outlined.Schedule, "Flexible schedules", "Daily runs happen around your chosen time. Android can delay them. Schedules start turned off.")
    }
}

@Composable fun AccountFilter(accounts: List<Account>, selected: String?, change: (String?) -> Unit) {
    if (accounts.size > 1) DropdownChip("Account", selected ?: "all", listOf("all" to "All accounts") + accounts.map { it.id to it.name.ifBlank { it.email } }, "all") { change(it.takeUnless { v -> v == "all" }) }
}

@Composable fun Home(vm: AppViewModel, state: AppState, filter: String?, changeFilter: (String?) -> Unit, nav: NavHostController) {
    var runSheet by remember { mutableStateOf(false) }
    val accounts = state.accounts.filter { filter == null || it.id == filter }
    Page("Gmail Summarizer") {
        if (state.accounts.isEmpty()) {
            SectionCard {
                EmptyState(Icons.Outlined.Inbox, "Connect your first Gmail account", "Add a Gmail account and an LLM profile, then create a preview digest.") {
                    Button(onClick = { nav.navigate("accounts") }) { Icon(Icons.Default.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Add Gmail account") }
                }
            }
            return@Page
        }
        PrimaryButton("Create digest", Icons.Outlined.AutoAwesome, enabled = state.accounts.any { it.enabled }) { runSheet = true }
        if (state.accounts.none { it.enabled }) Hint("Enable an account to create a digest.")
        if (state.accounts.size > 1) ChipRow { AccountFilter(state.accounts, filter, changeFilter) }
        accounts.forEach { account -> AccountCard(vm, state, account, nav) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
            Icon(Icons.Outlined.Info, null, Modifier.size(16.dp).padding(top = 2.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Schedules are approximate. Work needs a network connection and may wait for Android background limits.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (runSheet) RunSheet(vm, accounts, { runSheet = false }) { id -> runSheet = false; nav.navigate("run/$id") }
}

@Composable private fun AccountCard(vm: AppViewModel, state: AppState, account: Account, nav: NavHostController) {
    val latest = state.runs.firstOrNull { it.accountId == account.id }
    val lastSent = state.runs.firstOrNull { it.accountId == account.id && it.stage == Stage.Sent.name }
    val (statusLabel, statusTone) = when {
        !account.enabled -> "Disabled" to Tone.Neutral
        account.authPaused -> "Repair App Password" to Tone.Error
        account.llmId.isBlank() -> "No LLM profile" to Tone.Warning
        else -> "Active" to Tone.Success
    }
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Avatar(account.name.ifBlank { account.email })
            Column(Modifier.weight(1f)) {
                Text(account.name.ifBlank { account.email }, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (account.name.isNotBlank()) Hint(account.email, maxLines = 1)
            }
            StatusChip(statusLabel, statusTone)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MiniStat(Icons.AutoMirrored.Filled.Send, "Last delivery", lastSent?.let { friendlyStamp(it.updated) } ?: "None yet", Modifier.weight(1f))
            MiniStat(Icons.Outlined.Schedule, "Schedule", scheduleShort(account), Modifier.weight(1f))
        }
        if (latest != null) LatestRun(vm, latest) { nav.navigate("run/${latest.id}") }
        val owed = state.backlog.filter { it.accountId == account.id }.sortedBy { it.date }
        if (owed.isNotEmpty()) Backlog(vm, account, owed, running = state.runs.any { it.accountId == account.id && Stage.valueOf(it.stage) !in terminalStages })
        TextButton(onClick = { nav.navigate("account/${account.id}") }, contentPadding = PaddingValues(horizontal = 4.dp)) {
            Icon(Icons.Outlined.Tune, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Account settings")
        }
    }
}

/** Days that failed or were missed. They are tried again by the retry settings, or here on demand. */
@Composable private fun Backlog(vm: AppViewModel, account: Account, owed: List<BacklogItem>, running: Boolean) {
    var skip by remember { mutableStateOf<BacklogItem?>(null) }
    Surface(shape = MaterialTheme.shapes.medium, color = toneContainer(Tone.Warning), contentColor = toneContent(Tone.Warning)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${owed.size} missed ${if (owed.size == 1) "day" else "days"} waiting", style = MaterialTheme.typography.titleSmall)
            owed.forEach { item ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(item.date + if (item.stuck()) " · stopped after ${item.failures} tries" else "", style = MaterialTheme.typography.bodyMedium)
                        Text(item.reason, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    TextButton(onClick = { skip = item }) { Text("Skip") }
                }
            }
            val retry = when {
                account.schedule.retrySameDay && account.schedule.retryNextDay -> "Retried every ${account.schedule.retryHours} h and after the next run."
                account.schedule.retrySameDay -> "Retried every ${account.schedule.retryHours} h until the next run."
                account.schedule.retryNextDay -> "Retried after the next scheduled run."
                else -> "Automatic retry is off. Run them yourself."
            }
            Text(retry, style = MaterialTheme.typography.bodySmall)
            TextButton(enabled = !running, onClick = { vm.runBacklog(account.id) }, contentPadding = PaddingValues(horizontal = 0.dp)) { Text(if (running) "A run is in progress" else "Run backlog now · may use LLM tokens") }
        }
    }
    skip?.let { item -> Confirm("Skip ${item.date}?", "It leaves the backlog and will not be retried. Its mail is not marked delivered, so a later digest can still include it if it falls in that digest's window.", "Skip", { skip = null }) { skip = null; vm.skipBacklogDay(account.id, item.date) } }
}

@Composable private fun MiniStat(icon: ImageVector, label: String, value: String, modifier: Modifier = Modifier) {
    Surface(modifier, shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(icon, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(value, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable private fun LatestRun(vm: AppViewModel, run: RunRow, open: () -> Unit) {
    val running = Stage.valueOf(run.stage) !in terminalStages
    Surface(onClick = open, shape = MaterialTheme.shapes.medium, color = toneContainer(stageTone(run.stage)).copy(alpha = if (running) 1f else 0.6f), contentColor = toneContent(stageTone(run.stage))) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(if (running) "In progress · ${stageLabel(run.stage)}" else "Latest · ${stageLabel(run.stage)}", style = MaterialTheme.typography.titleSmall)
                    Text(friendlyStamp(run.created), style = MaterialTheme.typography.bodySmall)
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
            }
            if (running) {
                StageProgress(run.stage)
                if (run.status.isNotBlank()) Text(run.status, style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = { vm.cancel(run.id) }, contentPadding = PaddingValues(horizontal = 0.dp)) { Text("Cancel run") }
            }
        }
    }
}

fun scheduleLabel(account: Account): String = if (!account.schedule.enabled) "Daily schedule off" else runCatching {
    val zone = account.schedule.zone.takeIf(String::isNotBlank)?.let(ZoneId::of) ?: ZoneId.systemDefault()
    val next = nextDaily(Instant.now(), LocalTime.parse(account.schedule.time), zone).atZone(zone)
    "Next target: around ${next.format(DateTimeFormatter.ofPattern("d MMM HH:mm"))} (${zone.id})"
}.getOrDefault("Schedule needs attention")

private fun scheduleShort(account: Account): String = if (!account.schedule.enabled) "Off" else runCatching {
    val zone = account.schedule.zone.takeIf(String::isNotBlank)?.let(ZoneId::of) ?: ZoneId.systemDefault()
    "Daily ~${account.schedule.time} · next ${friendlyStamp(nextDaily(Instant.now(), LocalTime.parse(account.schedule.time), zone).toEpochMilli())}"
}.getOrDefault("Needs attention")

@Composable fun RunSheet(vm: AppViewModel, accounts: List<Account>, dismiss: () -> Unit, done: (String) -> Unit) {
    var selection by remember { mutableStateOf(accounts.filter { it.enabled }.map { it.id }.toSet()) }
    var preview by remember { mutableStateOf(true) }
    var hours by remember { mutableStateOf("") }
    var max by remember { mutableStateOf("") }
    var reprocess by remember { mutableStateOf(false) }
    var advanced by remember { mutableStateOf(false) }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = sheet, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Create digest", style = MaterialTheme.typography.headlineSmall)
            val enabled = accounts.filter { it.enabled }
            if (enabled.size > 1) {
                SectionLabel("Accounts")
                enabled.forEach { account -> Toggle(account.email, account.id in selection) { selection = if (it) selection + account.id else selection - account.id } }
            } else enabled.firstOrNull()?.let { KeyValue("Account", it.email) }
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SegmentedButton(selected = preview, onClick = { preview = true }, shape = SegmentedButtonDefaults.itemShape(0, 2), icon = { SegmentedButtonDefaults.Icon(preview) { Icon(Icons.Outlined.Visibility, null, Modifier.size(18.dp)) } }) { Text("Preview") }
                SegmentedButton(selected = !preview, onClick = { preview = false }, shape = SegmentedButtonDefaults.itemShape(1, 2), icon = { SegmentedButtonDefaults.Icon(!preview) { Icon(Icons.AutoMirrored.Filled.Send, null, Modifier.size(18.dp)) } }) { Text("Send") }
            }
            SectionCard(tone = if (preview) Tone.Primary else Tone.Warning) {
                Text(if (preview) "Fetches mail and calls your LLM. Nothing is emailed or marked delivered."
                    else "Generates and emails a separate digest from each account to its saved recipient.", style = MaterialTheme.typography.bodyMedium)
            }
            Surface(onClick = { advanced = !advanced }, shape = MaterialTheme.shapes.small, color = androidx.compose.ui.graphics.Color.Transparent) {
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Options for this run", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    Icon(if (advanced) Icons.Default.ExpandLess else Icons.Default.ExpandMore, if (advanced) "Hide options" else "Show options")
                }
            }
            if (advanced) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.weight(1f)) { Field("Lookback hours", hours, { hours = it.filter(Char::isDigit) }, numeric = true, hint = "Blank uses saved") }
                    Box(Modifier.weight(1f)) { Field("Email limit", max, { max = it.filter(Char::isDigit) }, numeric = true, hint = "Blank uses saved") }
                }
                Toggle("Include previously delivered emails", reprocess) { reprocess = it }
            }
            Hint("LLM requests may incur charges.")
            PrimaryButton(if (preview) "Create preview" else "Generate and email", if (preview) Icons.Outlined.AutoAwesome else Icons.AutoMirrored.Filled.Send, enabled = selection.isNotEmpty()) {
                vm.createRun(accounts.filter { it.id in selection }, preview, hours, max, reprocess, done)
            }
        }
    }
}

@Composable fun History(state: AppState, filter: String?, change: (String?) -> Unit, nav: NavHostController) {
    var status by rememberSaveable { mutableStateOf("all") }
    var days by rememberSaveable { mutableStateOf("all") }
    val runs = state.runs.filter { (filter == null || it.accountId == filter) && (status == "all" || it.stage == status) && (days == "all" || it.created >= System.currentTimeMillis() - days.toLong() * 86_400_000) }
    Page("History", subtitle = "${state.runs.size} run${if (state.runs.size == 1) "" else "s"}") {
        ChipRow {
            AccountFilter(state.accounts, filter, change)
            DropdownChip("Status", status, listOf("all" to "All statuses") + Stage.entries.map { it.name to stageLabel(it.name) }, "all") { status = it }
            DropdownChip("Date", days, listOf("all" to "All dates", "1" to "Last 24 hours", "7" to "Last 7 days", "30" to "Last 30 days"), "all") { days = it }
        }
        if (runs.isEmpty()) {
            EmptyState(Icons.Outlined.History, if (state.runs.isEmpty()) "No runs yet" else "No matching runs", if (state.runs.isEmpty()) "Previews and deliveries will appear here." else "Try a different filter.")
            return@Page
        }
        runs.groupBy { Instant.ofEpochMilli(it.created).atZone(ZoneId.systemDefault()).toLocalDate() }.forEach { (day, rows) ->
            val today = LocalDate.now()
            SectionLabel(when (day) { today -> "Today"; today.minusDays(1) -> "Yesterday"; else -> day.format(DateTimeFormatter.ofPattern("EEEE, d MMMM")) })
            rows.forEach { row -> HistoryRow(row, state.accounts.firstOrNull { it.id == row.accountId }?.email.orEmpty(), state.accounts.size > 1) { nav.navigate("run/${row.id}") } }
        }
    }
}

@Composable private fun HistoryRow(row: RunRow, email: String, showAccount: Boolean, open: () -> Unit) {
    val tone = stageTone(row.stage)
    Surface(onClick = open, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.size(40.dp).background(toneContainer(tone), CircleShape), contentAlignment = Alignment.Center) {
                Icon(stageIcon(row.stage), null, Modifier.size(20.dp), tint = toneAccent(tone))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stageLabel(row.stage), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    Text(Instant.ofEpochMilli(row.created).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm")), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (showAccount) Hint(email, maxLines = 1)
                if (row.status.isNotBlank()) Hint(row.status, maxLines = 2)
            }
        }
    }
}

fun stageIcon(stage: String): ImageVector = when (stage) {
    Stage.Sent.name -> Icons.Outlined.MarkEmailRead
    Stage.PreviewReady.name -> Icons.Outlined.Visibility
    Stage.Failed.name -> Icons.Outlined.ErrorOutline
    Stage.DeliveryUncertain.name, Stage.NeedsAttention.name -> Icons.Outlined.WarningAmber
    Stage.Cancelled.name -> Icons.Outlined.Block
    Stage.NoNewMail.name -> Icons.Outlined.Inbox
    Stage.ReadyToSend.name, Stage.Sending.name -> Icons.AutoMirrored.Filled.Send
    else -> Icons.Outlined.Sync
}

@Composable private fun SettingsScreen(state: AppState, nav: NavHostController) {
    Page("Settings") {
        SectionLabel("Connections")
        SettingRow("Accounts", countLabel(state.accounts.size, "Gmail account", "Add a Gmail account"), Icons.Outlined.AlternateEmail) { nav.navigate("accounts") }
        SettingRow("LLM profiles", countLabel(state.profiles.size, "profile", "Endpoint, model and API key"), Icons.Outlined.Memory) { nav.navigate("profiles") }
        SettingRow("Attachment passwords", countLabel(state.passwords.size, "local profile", "Open protected PDFs and archives"), Icons.Outlined.Key) { nav.navigate("passwords") }
        SectionLabel("Digest")
        SettingRow("Processing defaults", "Lookback ${state.processing.hours}h · up to ${state.processing.maxEmails ?: "unlimited"} emails", Icons.Outlined.Tune) { nav.navigate("processing") }
        SettingRow("Categories", "${state.processing.categories.size} categories", Icons.Outlined.Category) { nav.navigate("categories") }
        SettingRow("Ignored senders", countLabel(state.processing.ignored.size, "address", "Exact sender exclusions", "addresses"), Icons.Outlined.Block) { nav.navigate("ignored") }
        SettingRow("Prompts", "Advanced · system and user instructions", Icons.Outlined.Code) { nav.navigate("prompts") }
        SectionLabel("App")
        SettingRow("Appearance & privacy", "${state.preferences.theme} theme · history kept ${if (state.preferences.retention == 0) "until deleted" else "${state.preferences.retention} days"}", Icons.Outlined.Palette) { nav.navigate("privacy") }
        SettingRow("Diagnostics", "Connection tests and background work", Icons.Outlined.MonitorHeart) { nav.navigate("diagnostics") }
    }
}

private fun countLabel(count: Int, noun: String, empty: String, plural: String = "${noun}s") = when (count) { 0 -> empty; 1 -> "1 $noun"; else -> "$count $plural" }

@Composable private fun AccountsList(state: AppState, nav: NavHostController) {
    Page("Gmail accounts", nav) {
        Hint("Each account has its own credentials, recipients, history and processing records. Sign-in uses a Google App Password.")
        state.accounts.forEach { account ->
            val detail = listOf(account.email.takeIf { account.name.isNotBlank() }, if (!account.enabled) "Disabled" else if (account.authPaused) "Credentials need attention" else "Enabled").filterNotNull().joinToString(" · ")
            SettingRow(account.name.ifBlank { account.email }, detail, Icons.Outlined.AlternateEmail) { nav.navigate("account/${account.id}") }
        }
        if (state.accounts.isEmpty()) EmptyState(Icons.Outlined.AlternateEmail, "No accounts yet", "Add your first account to create a preview.")
        SecondaryButton("Add Gmail account", Icons.Default.Add) { nav.navigate("account/new") }
    }
}

@Composable private fun ProfilesList(state: AppState, nav: NavHostController) {
    Page("LLM profiles", nav) {
        Hint("Needs an Anthropic-compatible Messages endpoint with streaming. A profile is ready after a successful live test, which can use billable tokens.")
        state.profiles.forEach { p ->
            val tested = p.testedFingerprint == profileFingerprint(p)
            SettingRow(p.label.ifBlank { p.model }, "${p.model} · ${if (tested) "Test passed" else "Not tested"}", if (tested) Icons.Outlined.CheckCircle else Icons.Outlined.Memory) { nav.navigate("profile/${p.id}") }
        }
        if (state.profiles.isEmpty()) EmptyState(Icons.Outlined.Memory, "No LLM profiles", "Add the endpoint, model and API key used to write summaries.")
        SecondaryButton("Add LLM profile", Icons.Default.Add) { nav.navigate("profile/new") }
    }
}

@Composable private fun PasswordsList(state: AppState, nav: NavHostController) {
    Page("Attachment passwords", nav) {
        SectionCard(tone = Tone.Primary, title = "Stays on this device", icon = Icons.Outlined.Lock) {
            Text("Optional. Profiles are assigned per account; new accounts start with none. Fields and password candidates are never sent to the LLM.", style = MaterialTheme.typography.bodyMedium)
        }
        state.passwords.forEach { p -> SettingRow(p.label.ifBlank { "Untitled profile" }, "${p.fields.count { it.value.isNotBlank() }} fields · ${p.templates.size} templates · ${p.rules.size} rules", Icons.Outlined.Key) { nav.navigate("password/${p.id}") } }
        if (state.passwords.isEmpty()) EmptyState(Icons.Outlined.Key, "No password profiles", "Add one to open password-protected statements, such as bank or broker PDFs.")
        SecondaryButton("Add password profile", Icons.Default.Add) { nav.navigate("password/new") }
    }
}
