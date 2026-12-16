package dev.kaushik.gmailsummarizer.core.digest

import dev.kaushik.gmailsummarizer.core.logging.AppLog
import dev.kaushik.gmailsummarizer.core.logging.LogEvent
import dev.kaushik.gmailsummarizer.core.llm.hash
import dev.kaushik.gmailsummarizer.core.model.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

fun htmlEscape(value: String) = buildString { value.forEach { append(when (it) { '&' -> "&amp;"; '<' -> "&lt;"; '>' -> "&gt;"; '"' -> "&quot;"; '\'' -> "&#39;"; else -> it.toString() }) } }
object DigestRenderer {
    fun render(runId: String, snapshot: RunSnapshot, source: List<ParsedMail>, summary: SummaryResponse): DigestPayload {
        val diagnostic = AppLog.begin(LogEvent.DIGEST_RENDER, runId = runId)
        try {
            val issues = source.flatMap { it.issues } + summary.issues
            val attention = attention(issues, source)
            val actions = actionLines(summary, source)
            val date = Instant.ofEpochMilli(snapshot.started).atZone(ZoneId.of(snapshot.zone)).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
            val subject = "Gmail Digest - $date (${source.size} emails, last ${snapshot.processing.hours}h${if (attention.problems.isNotEmpty()) ", ${attention.problems.size} issue(s)" else ""})"
            val byId = source.associateBy { it.id }
            val groups = (snapshot.processing.categories.map { it.name } + "Uncategorized").distinct().map { category ->
                category to summary.emails.filter { it.category == category }.sortedByDescending { it.action_required }
            }.filter { it.second.isNotEmpty() }
            val text = buildString {
                append("$subject\nAccount: ${snapshot.account.email}\nTo: ${snapshot.account.recipient}\n\n${summary.overview}\n\n")
                if (summary.highlights.isNotEmpty()) { append("HIGHLIGHTS\n"); summary.highlights.forEach { append("• $it\n") }; append('\n') }
                actions.takeIf { it.isNotEmpty() }?.let { lines -> append("ACTION REQUIRED\n"); lines.forEach { append("• $it\n") }; append('\n') }
                if (attention.problems.isNotEmpty()) { append("NEEDS ATTENTION\n"); attention.problems.forEach { append("• $it\n") }; append('\n') }
                attention.notice?.let { append("Note: $it\n\n") }
                groups.forEach { (category, entries) ->
                    append("$category\n${"─".repeat(30)}\n")
                    entries.forEach { entry ->
                        val mail = byId.getValue(entry.id)
                        append("${if (entry.action_required) "[Action] " else ""}${mail.subject}\n${mail.sender}\n${entry.summary}\n")
                        entry.key_points.take(4).forEach { append("  • $it\n") }
                        if (entry.amounts.isNotEmpty()) append("Amounts: ${entry.amounts.joinToString("; ")}\n")
                        if (entry.deadlines.isNotEmpty()) append("Deadlines: ${entry.deadlines.joinToString("; ")}\n")
                        append('\n')
                    }
                }
                append("Generated on device using your configured LLM. Review original emails for full details.\n")
            }
            fun esc(value: String) = htmlEscape(value)
            val html = buildString {
                append("<!doctype html><html><head><meta charset=\"utf-8\"></head><body style=\"font-family:Arial,sans-serif;color:#18231f;max-width:720px;margin:24px auto;padding:16px\">")
                append("<h1>Gmail Digest</h1><p>${esc(snapshot.account.email)} · ${esc(date)} · ${source.size} emails</p><h2>Overview</h2><p>${esc(summary.overview)}</p>")
                if (summary.highlights.isNotEmpty()) { append("<h2>Highlights</h2><ul>"); summary.highlights.forEach { append("<li>${esc(it)}</li>") }; append("</ul>") }
                if (actions.isNotEmpty()) { append("<h2>Action required</h2><ul>"); actions.forEach { append("<li>${esc(it)}</li>") }; append("</ul>") }
                if (attention.problems.isNotEmpty()) { append("<h2>Needs attention</h2><ul>"); attention.problems.forEach { append("<li>${esc(it)}</li>") }; append("</ul>") }
                attention.notice?.let { append("<p style=\"color:#58645e;font-size:13px\">${esc(it)}</p>") }
                groups.forEach { (category, entries) ->
                    append("<h2>${esc(category)}</h2>")
                    val compact = snapshot.processing.categories.find { it.name == category }?.compact == true
                    entries.forEach { entry ->
                        val mail = byId.getValue(entry.id)
                        append("<div style=\"border-top:1px solid #ddd;padding:12px 0\"><${if (compact) "strong" else "h3"}>${if (entry.action_required) "Action: " else ""}${esc(mail.subject)}</${if (compact) "strong" else "h3"}>")
                        append("<p style=\"color:#58645e\">${esc(mail.sender)}</p><p>${esc(entry.summary)}</p>")
                        if (!compact && entry.key_points.isNotEmpty()) { append("<ul>"); entry.key_points.take(4).forEach { append("<li>${esc(it)}</li>") }; append("</ul>") }
                        if (entry.amounts.isNotEmpty()) append("<p>Amounts: ${esc(entry.amounts.joinToString("; "))}</p>")
                        if (entry.deadlines.isNotEmpty()) append("<p>Deadlines: ${esc(entry.deadlines.joinToString("; "))}</p>")
                        append("</div>")
                    }
                }
                append("<p>Generated on device using your configured LLM. Review original emails for full details.</p></body></html>")
            }
            return DigestPayload(snapshot, source.map { it.copy(body = "", attachments = it.attachments.map { a -> a.copy(text = "") }) }, summary, subject, text, html, "<$runId@gmail-summarizer.local>", issues, hash(snapshot.processing.systemPrompt + snapshot.processing.userPrompt))
        } catch (failure: Throwable) { diagnostic.failed(failure); throw failure }
        finally { diagnostic.close() }
    }
}
