package dev.kaushik.gmailsummarizer.core.digest

import dev.kaushik.gmailsummarizer.core.logging.AppLog
import dev.kaushik.gmailsummarizer.core.logging.LogEvent
import dev.kaushik.gmailsummarizer.core.llm.hash
import dev.kaushik.gmailsummarizer.core.model.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

fun htmlEscape(value: String) = buildString { value.forEach { append(when (it) { '&' -> "&amp;"; '<' -> "&lt;"; '>' -> "&gt;"; '"' -> "&quot;"; '\'' -> "&#39;"; else -> it.toString() }) } }

private val CONTROL_CHARS = Regex("\\p{Cc}")
private val FORMAT_CHARS = Regex("\\p{Cf}")
private val SPACES = Regex("\\s+")
private val SAFE_MAILTO = Regex("^[A-Za-z0-9._%+'-]{1,64}@[A-Za-z0-9.-]{1,190}\\.[A-Za-z]{2,24}$")

/**
 * Display name for a sender. The name is chosen by whoever sent the mail, so it is stripped of control and
 * direction-changing characters, cut to 80 characters, and dropped when it could pass for an address
 * ("support@bank.com" <evil@example.com>) or just repeats the address.
 */
fun cleanSenderName(personal: String?, address: String): String {
    val name = personal.orEmpty().replace(CONTROL_CHARS, " ").replace(FORMAT_CHARS, "").replace(SPACES, " ").trim().trim('"').trim().cappedCodePoints(80).trim()
    if (name.isEmpty() || name.any { it == '@' || it == '<' || it == '>' } || name.equals(address, ignoreCase = true)) return ""
    return name
}

/** Colours used by the digest email. Kept in one place so a test can check the contrast of every text/background pair. */
internal object DigestPalette {
    const val PAGE = "#f4f6f5"; const val CARD = "#ffffff"; const val TEXT = "#1f2933"; const val MUTED = "#5f6b76"; const val GREEN = "#0b5d4b"
    const val TILE = "#e8f3ef"; const val TILE_LABEL = "#3d4a44"; const val BOX = "#f4f6f5"; const val BORDER = "#d9e0dd"
    const val ACTION_FG = "#b3261e"; const val ACTION_BG = "#fdecea"; const val ATTN_FG = "#8a5a00"; const val ATTN_BG = "#fff4d6"; const val PILL_FG = "#ffffff"
    const val D_PAGE = "#101513"; const val D_CARD = "#1a211f"; const val D_TEXT = "#e8edeb"; const val D_MUTED = "#a9b5b0"; const val D_GREEN = "#7fd1b9"
    const val D_BOX = "#232b29"; const val D_BORDER = "#33403c"
    const val D_ACTION_FG = "#ffb4ab"; const val D_ACTION_BG = "#3a1512"; const val D_ATTN_FG = "#f5c26b"; const val D_ATTN_BG = "#3a2c0a"

    /** (name, foreground, background) pairs that carry text. */
    val pairs = listOf(
        Triple("text on card", TEXT, CARD), Triple("muted on card", MUTED, CARD), Triple("green on card", GREEN, CARD), Triple("muted on box", MUTED, BOX), Triple("text on box", TEXT, BOX),
        Triple("green on tile", GREEN, TILE), Triple("label on tile", TILE_LABEL, TILE), Triple("action box", ACTION_FG, ACTION_BG), Triple("attention box", ATTN_FG, ATTN_BG), Triple("action pill", PILL_FG, ACTION_FG),
        Triple("dark text", D_TEXT, D_CARD), Triple("dark muted", D_MUTED, D_CARD), Triple("dark green", D_GREEN, D_CARD), Triple("dark muted on box", D_MUTED, D_BOX), Triple("dark text on box", D_TEXT, D_BOX),
        Triple("dark green on box", D_GREEN, D_BOX), Triple("dark action box", D_ACTION_FG, D_ACTION_BG), Triple("dark attention box", D_ATTN_FG, D_ATTN_BG), Triple("dark text on page", D_TEXT, D_PAGE),
    )

    private fun channel(hex: String, from: Int): Double {
        val v = hex.substring(from, from + 2).toInt(16) / 255.0
        return if (v <= 0.03928) v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4)
    }
    private fun luminance(hex: String) = 0.2126 * channel(hex, 1) + 0.7152 * channel(hex, 3) + 0.0722 * channel(hex, 5)
    fun contrast(a: String, b: String): Double {
        val (hi, lo) = luminance(a).let { x -> luminance(b).let { y -> if (x >= y) x to y else y to x } }
        return (hi + 0.05) / (lo + 0.05)
    }
}

private const val TEXT_WIDTH = 78
private const val FONT = "-apple-system,'Segoe UI',Roboto,Arial,sans-serif"

/** Greedy word wrap at [TEXT_WIDTH] columns. Whitespace (including line breaks) collapses; words longer than a line stay whole. */
internal fun wrapText(text: String, first: String = "", rest: String = first): String {
    val words = text.trim().split(SPACES).filter { it.isNotEmpty() }
    if (words.isEmpty()) return first.trimEnd()
    val out = StringBuilder(); var line = StringBuilder(first); var empty = true
    for (word in words) {
        if (!empty && line.length + 1 + word.length > TEXT_WIDTH) { out.append(line).append('\n'); line = StringBuilder(rest); empty = true }
        if (!empty) line.append(' ')
        line.append(word); empty = false
    }
    return out.append(line).toString()
}

private fun senderText(name: String, address: String) = when {
    address.isBlank() -> name.ifBlank { "(unknown sender)" }
    name.isBlank() -> address
    else -> "$name <$address>"
}

private fun plural(count: Int, one: String, many: String) = if (count == 1) one else many

private fun attachmentLine(attachment: AttachmentText): String? {
    val reason = when (attachment.status) {
        ExtractionStatus.Ok -> return null
        ExtractionStatus.ProtectedNoCandidates -> "Not opened: no password profile is set"
        ExtractionStatus.PasswordNotFound -> "Not opened: none of your saved passwords worked"
        ExtractionStatus.UnsupportedEncryption -> "Not read: it uses an encryption the app cannot open"
        ExtractionStatus.TooLarge -> "Not read: larger than the size cap"
        ExtractionStatus.BudgetExceeded -> "Not read: the run's attachment budget was used up"
        ExtractionStatus.TimedOut -> "Not read: it took too long to open"
        ExtractionStatus.Corrupt -> "Not read: the file looks damaged"
        ExtractionStatus.Empty -> "Not read: no readable text"
        ExtractionStatus.UnsupportedType -> "Not read: file type not supported"
    }
    return "${attachment.filename.replace(CONTROL_CHARS, " ").cappedCodePoints(60)}. $reason"
}

/** At most [limit] problem lines for one email, with a trailing "and N more". */
private fun attachmentLines(mail: ParsedMail, limit: Int = 3): List<String> {
    val all = mail.attachments.mapNotNull(::attachmentLine)
    return if (all.size <= limit) all else all.take(limit) + "and ${all.size - limit} more attachment${if (all.size - limit == 1) "" else "s"} not read"
}

object DigestRenderer {
    fun render(runId: String, snapshot: RunSnapshot, source: List<ParsedMail>, summary: SummaryResponse): DigestPayload {
        val diagnostic = AppLog.begin(LogEvent.DIGEST_RENDER, runId = runId)
        try {
            val issues = source.flatMap { it.issues } + summary.issues
            val attention = attention(issues, source)
            val actions = actionItems(summary, source)
            val zone = ZoneId.of(snapshot.zone)
            val started = Instant.ofEpochMilli(snapshot.windowEnd).atZone(zone)
            val date = started.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
            val longDate = started.format(DateTimeFormatter.ofPattern("EEEE d MMM yyyy · HH:mm zzz", Locale.ENGLISH))
            val window = "last ${snapshot.processing.hours} ${plural(snapshot.processing.hours, "hour", "hours")}${if (snapshot.catchUp) " · catch-up for a missed day" else ""}"
            val subject = "Gmail Digest - $date (${if (snapshot.catchUp) "catch-up, " else ""}${source.size} emails, last ${snapshot.processing.hours}h${if (attention.problems.isNotEmpty()) ", ${attention.problems.size} issue(s)" else ""})"
            val byId = source.associateBy { it.id }
            val groups = (snapshot.processing.categories.map { it.name } + "Uncategorized").distinct().map { category ->
                category to summary.emails.filter { it.category == category }.sortedByDescending { it.action_required }
            }.filter { it.second.isNotEmpty() }
            val actionCount = summary.emails.count { it.action_required }
            val problemCount = attention.problems.size
            val counts = buildString {
                append("${source.size} ${plural(source.size, "email", "emails")} · $actionCount ${plural(actionCount, "needs", "need")} action")
                if (problemCount > 0) append(" · $problemCount ${plural(problemCount, "needs", "need")} attention")
            }

            val text = buildString {
                append("$subject\nAccount: ${snapshot.account.email}\nTo: ${snapshot.account.recipient}\n$longDate · $window\n$counts\n\n")
                append("OVERVIEW\n${wrapText(summary.overview)}\n\n")
                if (actions.isNotEmpty()) {
                    append("ACTION REQUIRED (${actions.size})\n")
                    actions.forEachIndexed { index, item ->
                        val label = "${index + 1}. "
                        append(wrapText(if (item.count > 1) "${item.subject} (${item.count} emails)" else item.subject, label.padStart(4), "    ")).append('\n')
                        append(wrapText("${senderText(item.senderName, item.sender)} · ${item.category}", "    ")).append('\n')
                    }
                    append('\n')
                }
                if (summary.highlights.isNotEmpty()) { append("HIGHLIGHTS\n"); summary.highlights.forEach { append(wrapText(it, "• ", "  ")).append('\n') }; append('\n') }
                if (attention.problems.isNotEmpty()) { append("NEEDS ATTENTION ($problemCount)\n"); attention.problems.forEach { append(wrapText(it, "• ", "  ")).append('\n') }; append('\n') }
                groups.forEach { (category, entries) ->
                    append("${category.uppercase()} (${entries.size} ${plural(entries.size, "email", "emails")})\n${"─".repeat(TEXT_WIDTH)}\n")
                    entries.forEach { entry ->
                        val mail = byId.getValue(entry.id)
                        append(wrapText("${if (entry.action_required) "[ACTION] " else ""}${mail.subject.ifBlank { "(no subject)" }}")).append('\n')
                        append(wrapText(senderText(mail.senderName, mail.sender))).append('\n')
                        append(wrapText(entry.summary)).append('\n')
                        entry.key_points.take(4).forEach { append(wrapText(it, "  • ", "    ")).append('\n') }
                        if (entry.amounts.isNotEmpty()) append(wrapText("Amounts: ${entry.amounts.joinToString("; ")}", "", "  ")).append('\n')
                        if (entry.deadlines.isNotEmpty()) append(wrapText("Deadlines: ${entry.deadlines.joinToString("; ")}", "", "  ")).append('\n')
                        attachmentLines(mail).forEach { append(wrapText(if (it.startsWith("and ")) it else "Attachment: $it", "", "  ")).append('\n') }
                        append('\n')
                    }
                }
                append(wrapText("Generated on device using your configured LLM. Review original emails for full details.")).append('\n')
                attention.notice?.let { append(wrapText(it)).append('\n') }
            }

            fun esc(value: String) = htmlEscape(value)
            fun multiline(value: String) = esc(value.trim()).replace("\r\n", "\n").replace("\n", "<br>")
            fun address(value: String, link: Boolean) = when {
                link && SAFE_MAILTO.matches(value) -> "<a class=\"gr\" href=\"mailto:${esc(value)}\" style=\"color:${DigestPalette.GREEN};text-decoration:none\">${esc(value)}</a>"
                else -> esc(value)
            }
            fun senderHtml(name: String, value: String, link: Boolean = true) = when {
                value.isBlank() -> esc(name.ifBlank { "(unknown sender)" })
                name.isBlank() -> address(value, link)
                else -> "${esc(name)} &lt;${address(value, link)}&gt;"
            }
            fun tile(value: Int, label: String, fg: String, bg: String, extra: String = "", width: Int) =
                "<td width=\"$width%\" style=\"padding:0 3px\"><div class=\"tl$extra\" style=\"background:$bg;border-radius:6px;padding:10px 4px;text-align:center;color:$fg\"><div class=\"nm\" style=\"font-size:26px;font-weight:bold;line-height:1.1\">$value</div><div style=\"font-size:12px\">${esc(label)}</div></div></td>"
            fun heading(label: String, right: String = "") =
                "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" style=\"margin:22px 0 8px\"><tr><td><h2 class=\"gr\" style=\"margin:0;font-size:13px;letter-spacing:.08em;text-transform:uppercase;color:${DigestPalette.GREEN}\">${esc(label)}</h2></td>" +
                    (if (right.isEmpty()) "" else "<td align=\"right\" class=\"mu\" style=\"font-size:12px;color:${DigestPalette.MUTED}\">${esc(right)}</td>") + "</tr></table>"
            fun listBox(kind: String, title: String, bg: String, fg: String, items: List<String>, ordered: Boolean = false) =
                "<div class=\"$kind\" style=\"margin-top:18px;padding:10px 14px;background:$bg;color:$fg;border-left:4px solid $fg;border-radius:4px\"><div style=\"font-size:13px;font-weight:bold;letter-spacing:.06em;text-transform:uppercase\">${esc(title)}</div>" +
                    "<${if (ordered) "ol" else "ul"} style=\"margin:6px 0 0;padding-left:20px\">${items.joinToString("") { "<li style=\"margin:3px 0\">$it</li>" }}</${if (ordered) "ol" else "ul"}></div>"
            fun valueBox(title: String, values: List<String>, pad: String, width: String) =
                "<td class=\"st\" width=\"$width\" valign=\"top\" style=\"padding:$pad\"><div class=\"bx\" style=\"background:${DigestPalette.BOX};border-radius:4px;padding:8px 10px;font-size:13px\"><div class=\"mu\" style=\"font-size:11px;letter-spacing:.06em;text-transform:uppercase;color:${DigestPalette.MUTED}\">$title</div>${values.joinToString("<br>") { esc(it) }}</div></td>"

            val html = buildString {
                append("<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><meta name=\"color-scheme\" content=\"light dark\"><meta name=\"supported-color-schemes\" content=\"light dark\"><title>${esc(subject)}</title>")
                append("<style>@media(max-width:480px){.st{display:block!important;width:100%!important;padding:0 0 6px!important}}")
                append("@media print{.cd{page-break-inside:avoid}h2,h3{page-break-after:avoid}}")
                append("@media(prefers-color-scheme:dark){.pg{background:${DigestPalette.D_PAGE}!important}.wr{background:${DigestPalette.D_CARD}!important;color:${DigestPalette.D_TEXT}!important}")
                append(".mu{color:${DigestPalette.D_MUTED}!important}.gr,.gr a{color:${DigestPalette.D_GREEN}!important}.cd{border-color:${DigestPalette.D_BORDER}!important}.bx,.tl{background:${DigestPalette.D_BOX}!important;color:${DigestPalette.D_TEXT}!important}")
                append(".ax{background:${DigestPalette.D_ACTION_BG}!important;color:${DigestPalette.D_ACTION_FG}!important;border-color:${DigestPalette.D_ACTION_FG}!important}.at{background:${DigestPalette.D_ATTN_BG}!important;color:${DigestPalette.D_ATTN_FG}!important;border-color:${DigestPalette.D_ATTN_FG}!important}}</style></head>")
                append("<body style=\"margin:0;padding:0;background:${DigestPalette.PAGE};font-family:$FONT;font-size:15px;line-height:1.5;color:${DigestPalette.TEXT}\">")
                append("<div style=\"display:none;max-height:0;overflow:hidden;opacity:0;font-size:1px;line-height:1px\">${esc(counts)}&zwnj;&nbsp;&zwnj;&nbsp;&zwnj;&nbsp;</div>")
                append("<table role=\"presentation\" class=\"pg\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" style=\"background:${DigestPalette.PAGE}\"><tr><td align=\"center\" style=\"padding:16px 8px\">")
                append("<table role=\"presentation\" class=\"wr\" width=\"640\" cellpadding=\"0\" cellspacing=\"0\" style=\"width:100%;max-width:640px;background:${DigestPalette.CARD};border-radius:8px;overflow-wrap:anywhere;word-break:break-word\"><tr><td style=\"padding:24px\">")
                append("<h1 class=\"gr\" style=\"margin:0;font-size:13px;letter-spacing:.12em;text-transform:uppercase;color:${DigestPalette.GREEN}\">Gmail Digest</h1>")
                append("<div style=\"margin-top:4px;font-size:20px;font-weight:bold;line-height:1.3\">${esc(longDate)}</div>")
                append("<div class=\"mu\" style=\"font-size:13px;color:${DigestPalette.MUTED}\">${esc(snapshot.account.email)} · ${esc(window)}</div>")
                val tiles = listOfNotNull(
                    tile(source.size, plural(source.size, "email", "emails"), DigestPalette.GREEN, DigestPalette.TILE, width = if (problemCount > 0) 34 else 50),
                    tile(actionCount, plural(actionCount, "needs action", "need action"), if (actionCount > 0) DigestPalette.ACTION_FG else DigestPalette.GREEN, if (actionCount > 0) DigestPalette.ACTION_BG else DigestPalette.TILE, if (actionCount > 0) " ax" else "", if (problemCount > 0) 33 else 50),
                    if (problemCount > 0) tile(problemCount, plural(problemCount, "needs attention", "need attention"), DigestPalette.ATTN_FG, DigestPalette.ATTN_BG, " at", 33) else null,
                )
                append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" style=\"margin:16px -3px 0\"><tr>${tiles.joinToString("")}</tr></table>")
                append(heading("Overview")).append("<div style=\"font-size:16px\">${multiline(summary.overview)}</div>")
                if (actions.isNotEmpty()) append(listBox("ax", "Action required (${actions.size})", DigestPalette.ACTION_BG, DigestPalette.ACTION_FG, actions.map { item ->
                    "<strong>${esc(item.subject)}</strong>${if (item.count > 1) " (${item.count} emails)" else ""}<div style=\"font-size:13px\">${senderHtml(item.senderName, item.sender, link = false)} · ${esc(item.category)}</div>"
                }, ordered = true))
                if (summary.highlights.isNotEmpty()) { append(heading("Highlights")); append("<ul style=\"margin:0;padding-left:20px\">${summary.highlights.joinToString("") { "<li style=\"margin:3px 0\">${esc(it)}</li>" }}</ul>") }
                if (attention.problems.isNotEmpty()) append(listBox("at", "Needs attention ($problemCount)", DigestPalette.ATTN_BG, DigestPalette.ATTN_FG, attention.problems.map(::esc)))
                groups.forEach { (category, entries) ->
                    append(heading(category, "${entries.size} ${plural(entries.size, "email", "emails")}"))
                    val compact = snapshot.processing.categories.find { it.name == category }?.compact == true
                    entries.forEach { entry ->
                        val mail = byId.getValue(entry.id)
                        val pill = if (entry.action_required) "<span style=\"display:inline-block;background:${DigestPalette.ACTION_FG};color:${DigestPalette.PILL_FG};font-size:11px;font-weight:bold;letter-spacing:.06em;padding:1px 6px;border-radius:3px;margin-right:6px;vertical-align:middle\">ACTION</span>" else ""
                        val title = esc(mail.subject.ifBlank { "(no subject)" })
                        append("<div class=\"cd\" style=\"margin:0 0 12px;padding:${if (compact) "10px 14px" else "14px"};border:1px solid ${DigestPalette.BORDER};border-radius:6px\">")
                        append(if (compact) "<div style=\"font-size:14px;font-weight:bold\">$pill$title</div>" else "<h3 style=\"margin:0;font-size:16px;line-height:1.35\">$pill$title</h3>")
                        append("<div class=\"mu\" style=\"margin-top:2px;font-size:13px;color:${DigestPalette.MUTED}\">${senderHtml(mail.senderName, mail.sender)}</div>")
                        append("<div style=\"margin-top:8px\">${esc(entry.summary)}</div>")
                        if (!compact && entry.key_points.isNotEmpty()) append("<ul style=\"margin:8px 0 0;padding-left:20px\">${entry.key_points.take(4).joinToString("") { "<li style=\"margin:2px 0\">${esc(it)}</li>" }}</ul>")
                        if (compact) {
                            if (entry.amounts.isNotEmpty()) append("<div class=\"mu\" style=\"margin-top:6px;font-size:13px;color:${DigestPalette.MUTED}\">Amounts: ${esc(entry.amounts.joinToString("; "))}</div>")
                            if (entry.deadlines.isNotEmpty()) append("<div class=\"mu\" style=\"margin-top:2px;font-size:13px;color:${DigestPalette.MUTED}\">Deadlines: ${esc(entry.deadlines.joinToString("; "))}</div>")
                        } else if (entry.amounts.isNotEmpty() || entry.deadlines.isNotEmpty()) {
                            val both = entry.amounts.isNotEmpty() && entry.deadlines.isNotEmpty()
                            append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" style=\"margin-top:10px\"><tr>")
                            if (entry.amounts.isNotEmpty()) append(valueBox("Amounts", entry.amounts, if (both) "0 4px 0 0" else "0", if (both) "50%" else "100%"))
                            if (entry.deadlines.isNotEmpty()) append(valueBox("Deadlines", entry.deadlines, if (both) "0 0 0 4px" else "0", if (both) "50%" else "100%"))
                            append("</tr></table>")
                        }
                        attachmentLines(mail).takeIf { it.isNotEmpty() }?.let { lines ->
                            append("<div class=\"at\" style=\"margin-top:10px;padding:8px 10px;background:${DigestPalette.ATTN_BG};color:${DigestPalette.ATTN_FG};border-left:4px solid ${DigestPalette.ATTN_FG};border-radius:4px;font-size:13px\">${lines.joinToString("<br>") { if (it.startsWith("and ")) esc(it) else "<strong>Attachment:</strong> ${esc(it)}" }}</div>")
                        }
                        append("</div>")
                    }
                }
                append("<div class=\"mu\" style=\"margin-top:22px;font-size:12px;color:${DigestPalette.MUTED}\">Generated on device using your configured LLM. Review original emails for full details.")
                attention.notice?.let { append("<br>${esc(it)}") }
                append("</div></td></tr></table></td></tr></table></body></html>")
            }
            return DigestPayload(snapshot, source.map { it.copy(body = "", attachments = it.attachments.map { a -> a.copy(text = "") }) }, summary, subject, text, html, "<$runId@gmail-summarizer.local>", issues, hash(snapshot.processing.systemPrompt + snapshot.processing.userPrompt))
        } catch (failure: Throwable) { diagnostic.failed(failure); throw failure }
        finally { diagnostic.close() }
    }
}
