package dev.kaushik.gmailsummarizer.core.mail

import dev.kaushik.gmailsummarizer.core.logging.AppLog
import dev.kaushik.gmailsummarizer.core.logging.LogEvent
import com.sun.mail.imap.IMAPFolder
import com.sun.mail.imap.IMAPMessage
import dev.kaushik.gmailsummarizer.core.attachments.*
import dev.kaushik.gmailsummarizer.core.data.Repository
import dev.kaushik.gmailsummarizer.core.digest.attachmentIssueText
import dev.kaushik.gmailsummarizer.core.digest.cleanSenderName
import dev.kaushik.gmailsummarizer.core.domain.*
import dev.kaushik.gmailsummarizer.core.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import java.util.Date
import java.util.Properties
import javax.inject.Inject
import javax.mail.*
import javax.mail.internet.*
import javax.mail.search.*
import kotlin.coroutines.coroutineContext

private val UID_FIELD = Regex("\\bUID ([0-9]+)")
private val GM_MSGID_FIELD = Regex("X-GM-MSGID ([0-9]+)")

/** Envelope facts kept in memory only (never persisted) so repeat runs skip re-fetching them. */
private data class CachedHeader(val sender: String, val subject: String, val date: Long?, val invalidDate: Boolean, val providerId: String, val rfcId: String?, val ownDigest: Boolean, val senderName: String = "")

private object HeaderCache {
    private const val MAX_ENTRIES = 6000
    private const val TTL_MS = 6 * 3_600_000L
    private class Entry(val header: CachedHeader, val at: Long)
    private val entries = object : LinkedHashMap<String, Entry>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > MAX_ENTRIES
    }
    private fun key(account: String, mailbox: String, validity: Long, uid: Long) = "$account|$mailbox|$validity|$uid"
    @Synchronized fun snapshot(account: String, mailbox: String, validity: Long): Map<Long, CachedHeader> {
        val now = System.currentTimeMillis()
        val prefix = "$account|$mailbox|$validity|"
        entries.entries.removeAll { now - it.value.at > TTL_MS }
        return entries.filterKeys { it.startsWith(prefix) }.mapKeys { it.key.removePrefix(prefix).toLong() }.mapValues { it.value.header }
    }
    @Synchronized fun remember(account: String, mailbox: String, validity: Long, headers: Map<Long, CachedHeader>) {
        val now = System.currentTimeMillis()
        headers.forEach { (uid, header) -> entries[key(account, mailbox, validity, uid)] = Entry(header, now) }
    }
}

class GmailTransport @Inject constructor(private val repo: Repository, private val extractor: LocalExtractor) : MailSource, DigestDelivery {
    private val tabFilterSkipped = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    override fun tabFilterSkipped(accountId: String): Boolean = tabFilterSkipped[accountId] == true
    /** UIDs in the folder that match a Gmail search [term] (X-GM-RAW), or null when the search cannot be run. */
    private fun searchUids(folder: IMAPFolder, term: String): Set<Long>? = try {
        val found = mutableSetOf<Long>()
        var supported = false
        folder.doCommand { protocol ->
            if (protocol.hasCapability("X-GM-EXT-1")) {
                supported = true
                val responses = protocol.command("UID SEARCH X-GM-RAW \"$term\"", null)
                for (response in responses) {
                    val text = response.toString()
                    if (text.startsWith("* SEARCH")) found += text.removePrefix("* SEARCH").trim().split(' ').mapNotNull { it.toLongOrNull() }
                }
                protocol.notifyResponseHandlers(responses)
                protocol.handleResult(responses.last())
            }
            null
        }
        if (supported) found else null
    } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel } catch (_: Exception) { null }
    private fun session(): Session = Session.getInstance(Properties().apply {
        setProperty("mail.imaps.host", "imap.gmail.com")
        setProperty("mail.imaps.port", "993")
        setProperty("mail.imaps.ssl.enable", "true")
        setProperty("mail.imaps.ssl.checkserveridentity", "true")
        setProperty("mail.imaps.peek", "true")
        setProperty("mail.imaps.connectiontimeout", "20000")
        setProperty("mail.imaps.timeout", "30000")
        setProperty("mail.imaps.writetimeout", "30000")
        // Larger chunks mean fewer IMAP round-trips per body/attachment part. Partial fetch stays on so
        // boundedRead can still stop early on oversized parts.
        setProperty("mail.imaps.fetchsize", "262144")
        setProperty("mail.smtp.host", "smtp.gmail.com")
        setProperty("mail.smtp.port", "587")
        setProperty("mail.smtp.auth", "true")
        setProperty("mail.smtp.starttls.enable", "true")
        setProperty("mail.smtp.starttls.required", "true")
        setProperty("mail.smtp.ssl.checkserveridentity", "true")
        setProperty("mail.smtp.connectiontimeout", "20000")
        setProperty("mail.smtp.timeout", "30000")
        setProperty("mail.smtp.writetimeout", "30000")
        setProperty("mail.debug", "false")
    })
    private suspend fun <T> read(account: Account, block: suspend (Store) -> T): T = withContext(Dispatchers.IO) {
        val diagnostic = AppLog.begin(LogEvent.MAIL_READ)
        try {
            val store = session().getStore("imaps")
            try {
                store.connect("imap.gmail.com", 993, account.email, repo.secret(account.credentialRef))
                block(store)
            } catch (_: AuthenticationFailedException) { throw AppFailure("MAIL_AUTH", "App Password rejected. Check two-step verification and your Google account policy.") }
            catch (failure: AppFailure) { throw failure }
            catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
            catch (_: Exception) { throw AppFailure("MAIL_NETWORK", "Could not read Gmail over verified TLS. Check network and mailbox settings.", true) }
            finally { runCatching { store.close() } }
        } catch (failure: Throwable) { diagnostic.failed(failure); throw failure }
        finally { diagnostic.close() }
    }
    override suspend fun testRead(accountId: AccountId): ConnectionCheck {
        val diagnostic = AppLog.begin(LogEvent.MAIL_TEST_READ)
        try {
            val account = repo.get<Account>(accountId.value) ?: throw AppFailure("ACCOUNT_REMOVED", "Account was removed.")
            return read(account) { store ->
                val folder = store.getFolder(account.mailbox)
                try { folder.open(Folder.READ_ONLY); ConnectionCheck("Read mail", true, "IMAPS login and read-only mailbox access succeeded.") }
                finally { if (folder.isOpen) folder.close(false) }
            }
        } catch (failure: Throwable) { diagnostic.failed(failure); throw failure }
        finally { diagnostic.close() }
    }
    override suspend fun listMailboxes(accountId: AccountId): List<String> {
        val diagnostic = AppLog.begin(LogEvent.MAIL_LIST_MAILBOXES)
        try {
            val account = repo.get<Account>(accountId.value) ?: throw AppFailure("ACCOUNT_REMOVED", "Account was removed.")
            return read(account) { it.defaultFolder.list("*").filter { folder -> folder.type and Folder.HOLDS_MESSAGES != 0 }.map(Folder::getFullName) }
        } catch (failure: Throwable) { diagnostic.failed(failure); throw failure }
        finally { diagnostic.close() }
    }
    override suspend fun listCandidates(account: Account, since: Long, until: Long): List<MailHeader> = read(account) { store ->
        val diagnostic = AppLog.begin(LogEvent.MAIL_LIST_CANDIDATES)
        try {
            val folder = store.getFolder(account.mailbox) as IMAPFolder
            try {
                folder.open(Folder.READ_ONLY)
                // The date search stays live on every run, so deleted or moved mail never lingers. Only the
                // expensive per-message envelope and X-GM-MSGID fetches are skipped for UIDs seen before.
                var candidates = folder.search(ReceivedDateTerm(ComparisonTerm.GE, Date(since - 86_400_000)))
                // Gmail inbox tabs (INBOX only). Each mail's tabs are kept for the model; with a partial tab choice only the
                // chosen tabs plus mail in no tab are kept. If any search fails, all mail is kept and the run says so.
                var tabsOf: Map<Long, List<GmailTab>> = emptyMap()
                tabFilterSkipped[account.id] = false
                if (account.mailbox.equals("INBOX", ignoreCase = true)) {
                    val day = java.time.Instant.ofEpochMilli(since - 86_400_000).atZone(java.time.ZoneOffset.UTC).toLocalDate().toString().replace('-', '/')
                    val perTab = GmailTab.entries.associateWith { tab -> searchUids(folder, "after:$day ${tab.term}") }
                    val filtering = tabFilterApplies(account.mailbox, account.tabs)
                    val chosen = if (filtering) searchUids(folder, tabSearchTerm(account.tabs, day)) else null
                    if (perTab.values.any { it == null } || (filtering && chosen == null)) tabFilterSkipped[account.id] = filtering
                    else {
                        tabsOf = tabsByUid(perTab.mapValues { it.value!! })
                        if (chosen != null) {
                            folder.fetch(candidates, FetchProfile().apply { add(UIDFolder.FetchProfileItem.UID) })
                            candidates = candidates.filter { message -> folder.getUID(message) in chosen }.toTypedArray()
                        }
                    }
                }
                if (candidates.size > 10000) throw AppFailure("MAIL_CANDIDATE_BUDGET", "Over 10,000 candidates. Reduce lookback or choose a narrower mailbox.")
                folder.fetch(candidates, FetchProfile().apply { add(UIDFolder.FetchProfileItem.UID) })
                val uidValidity = folder.uidValidity
                val cached = HeaderCache.snapshot(account.id, account.mailbox, uidValidity)
                val fresh = candidates.filter { message -> folder.getUID(message).let { it > 0 && it !in cached } }
                if (fresh.isNotEmpty()) folder.fetch(fresh.toTypedArray(), FetchProfile().apply { add(FetchProfile.Item.ENVELOPE); add("Message-ID"); add("X-Gmail-Summarizer") })
                val gmailIds = mutableMapOf<Long, String>()
                // Gmail's stable ID survives mailbox moves and UIDVALIDITY changes. Fall back to
                // mailbox/UIDVALIDITY/UID only when the provider extension is unavailable.
                for (group in fresh.chunked(250)) {
                    val uids = group.map { folder.getUID(it) }.filter { it > 0 }
                    if (uids.isEmpty()) continue
                    folder.doCommand { protocol ->
                        if (protocol.hasCapability("X-GM-EXT-1")) {
                            val responses = protocol.command("UID FETCH ${uids.joinToString(",")} (UID X-GM-MSGID)", null)
                            for (response in responses) {
                                val line = response.toString()
                                val uid = UID_FIELD.find(line)?.groupValues?.get(1)?.toLongOrNull()
                                val stable = GM_MSGID_FIELD.find(line)?.groupValues?.get(1)
                                if (uid != null && stable != null) gmailIds[uid] = stable
                            }
                            protocol.notifyResponseHandlers(responses)
                            protocol.handleResult(responses.last())
                        }
                        null
                    }
                }
                val learned = mutableMapOf<Long, CachedHeader>()
                for (message in fresh) {
                    coroutineContext.ensureActive()
                    val uid = folder.getUID(message)
                    if (uid <= 0) continue
                    val subject = message.subject.orEmpty().take(4096)
                    val from = message.from?.firstOrNull() as? InternetAddress
                    val sender = from?.address.orEmpty()
                    learned[uid] = CachedHeader(sender, subject, message.sentDate?.time ?: message.receivedDate?.time, message.sentDate == null,
                        gmailIds[uid]?.let { "gmail:$it" } ?: "imap:${account.mailbox}:$uidValidity:$uid",
                        message.getHeader("Message-ID")?.firstOrNull()?.take(1000),
                        message.getHeader("X-Gmail-Summarizer") != null || (subject.startsWith("Gmail Digest - ") && sender.equals(account.email, true)), cleanSenderName(from?.personal, sender))
                }
                HeaderCache.remember(account.id, account.mailbox, uidValidity, learned)
                AppLog.event(LogEvent.MAIL_HEADER_CACHE, count = candidates.size - fresh.size)
                candidates.reversed().mapNotNull { message ->
                    coroutineContext.ensureActive()
                    val uid = folder.getUID(message)
                    val known = learned[uid] ?: cached[uid] ?: return@mapNotNull null
                    val date = known.date ?: until
                    if (date < since || date > until) return@mapNotNull null
                    MailHeader(MailReference(account.id, account.mailbox, uidValidity, uid, known.providerId, known.rfcId), known.sender, known.subject, date, known.ownDigest, known.invalidDate, known.senderName, tabsOf[uid].orEmpty())
                }
            } finally { if (folder.isOpen) folder.close(false) }
        } catch (failure: Throwable) { diagnostic.failed(failure); throw failure }
        finally { diagnostic.close() }
    }
    override suspend fun readMessage(account: Account, header: MailHeader, id: Int, settings: Processing, passwords: PasswordProfile?, budget: ExtractionBudget): ParsedMail =
        read(account) { store -> readOne(store, header, id, settings, passwords, budget) }
    /** One IMAP login serves the whole chunk; per-email failures are returned, connection failures are thrown. */
    override suspend fun readMessages(account: Account, items: List<Pair<Int, MailHeader>>, settings: Processing, passwords: PasswordProfile?, budget: () -> ExtractionBudget): List<Result<ParsedMail>> = read(account) { store ->
        // One SELECT per mailbox for the whole slice, plus one batched BODYSTRUCTURE fetch, instead of an
        // open/close and several structure round-trips per email.
        val folders = mutableMapOf<String, IMAPFolder>()
        try {
            items.groupBy { it.second.reference.mailbox }.forEach { (mailbox, group) ->
                val folder = (store.getFolder(mailbox) as IMAPFolder).also { folders[mailbox] = it }
                runCatching {
                    folder.open(Folder.READ_ONLY)
                    val messages = group.mapNotNull { folder.getMessageByUID(it.second.reference.uid) }.toTypedArray()
                    if (messages.isNotEmpty()) folder.fetch(messages, FetchProfile().apply { add(FetchProfile.Item.CONTENT_INFO) })
                }
            }
            items.map { (id, header) ->
                try { Result.success(readOne(store, header, id, settings, passwords, budget(), folders[header.reference.mailbox]?.takeIf { it.isOpen })) }
                catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
                catch (failure: AppFailure) { Result.failure(failure) }
                catch (_: Exception) { Result.failure(AppFailure("MAIL_NETWORK", "Could not read Gmail over verified TLS. Check network and mailbox settings.", true)) }
            }
        } finally { folders.values.forEach { folder -> runCatching { if (folder.isOpen) folder.close(false) } } }
    }
    /** [shared]: an already-open folder owned by the caller; otherwise this opens and closes its own. */
    private suspend fun readOne(store: Store, header: MailHeader, id: Int, settings: Processing, passwords: PasswordProfile?, budget: ExtractionBudget, shared: IMAPFolder? = null): ParsedMail {
        val diagnostic = AppLog.begin(LogEvent.MAIL_READ_MESSAGE)
        return try {
            val folder = shared ?: store.getFolder(header.reference.mailbox) as IMAPFolder
            try {
                if (shared == null) folder.open(Folder.READ_ONLY)
                if (folder.uidValidity != header.reference.uidValidity) throw AppFailure("MAIL_ID_CHANGED", "Mailbox identity changed. Start a fresh run.")
                val message = folder.getMessageByUID(header.reference.uid) as? IMAPMessage ?: throw AppFailure("MAIL_MISSING", "A source email is no longer available.")
                message.setPeek(true)
                val attachments = mutableListOf<AttachmentText>()
                val issues = mutableListOf<Issue>()
                var parts = 0
                suspend fun parse(part: Part, depth: Int): String {
                    coroutineContext.ensureActive(); budget.check()
                    if (++parts > 100 || depth > 15) { issues += Issue("MIME_BUDGET", "MIME nesting or part limit reached.", id); return "" }
                    val filename = part.fileName?.let { runCatching { MimeUtility.decodeText(it) }.getOrDefault(it) }?.take(512)
                    if (filename != null || part.disposition.equals(Part.ATTACHMENT, true)) {
                        if (part.isMimeType("image/*")) return ""
                        val name = filename ?: "attachment"
                        // Don't download what the extractor can't read anyway (video, audio, .ics, .exe, ...).
                        if (name.substringAfterLast('.', "").lowercase() !in LocalExtractor.SUPPORTED_EXTENSIONS) {
                            attachments += AttachmentText(name, status = ExtractionStatus.UnsupportedType)
                            return ""
                        }
                        // Gmail reports the encoded size; skip oversized parts without transferring them.
                        val declared = part.size
                        val limit = minOf(settings.attachmentMb?.toLong()?.times(1024 * 1024) ?: Long.MAX_VALUE, 25L * 1024 * 1024)
                        if (declared > 0 && declared * 3 / 4 > limit) {
                            attachments += AttachmentText(name, status = ExtractionStatus.TooLarge)
                            issues += Issue("ATTACHMENT_${ExtractionStatus.TooLarge}", attachmentIssueText(name, ExtractionStatus.TooLarge), id)
                            return ""
                        }
                        val max = minOf(settings.attachmentMb?.toLong()?.times(1024 * 1024) ?: Long.MAX_VALUE, 25L * 1024 * 1024).toInt()
                        val result = try {
                            val bytes = part.inputStream.use { boundedRead(it, max) }
                            if (!budget.admit(bytes.size)) AttachmentText(name, status = ExtractionStatus.BudgetExceeded)
                            else extractor.extract(AttachmentInput(name, bytes, PasswordCandidates.generate(passwords, header.sender, name), settings.attachmentChars), budget)
                        } catch (failure: AppFailure) { AttachmentText(name, status = ExtractionStatus.TooLarge) }
                        attachments += result
                        if (result.status != ExtractionStatus.Ok) issues += Issue("ATTACHMENT_${result.status}", attachmentIssueText(name, result.status), id)
                        if (result.truncated) issues += Issue("ATTACHMENT_TRUNCATED", "Attachment \"$name\" was trimmed to the text or page cap.", id)
                        return ""
                    }
                    if (part.isMimeType("multipart/*")) {
                        val multipart = part.content as Multipart
                        val bodies = (0 until minOf(multipart.count, 100)).map { index -> multipart.getBodyPart(index) }
                        if (part.isMimeType("multipart/alternative")) {
                            val best = bodies.firstOrNull { it.isMimeType("text/plain") && it.fileName == null } ?: bodies.firstOrNull { it.isMimeType("text/html") && it.fileName == null } ?: bodies.firstOrNull()
                            return best?.let { parse(it, depth + 1) }.orEmpty()
                        }
                        return bodies.map { parse(it, depth + 1) }.filter(String::isNotBlank).joinToString("\n")
                    }
                    if (part.isMimeType("text/plain") || part.isMimeType("text/html")) {
                        val bytes = part.inputStream.use { boundedRead(it, 2 * 1024 * 1024) }
                        val charset = runCatching { ContentType(part.contentType).getParameter("charset")?.let { java.nio.charset.Charset.forName(it) } }.getOrNull() ?: Charsets.UTF_8
                        val text = bytes.toString(charset)
                        return if (part.isMimeType("text/html")) Jsoup.parse(text).apply { select("script,style,head").remove() }.text() else text
                    }
                    return ""
                }
                val rawBody = parse(message, 0)
                val body = rawBody.cappedCodePoints(settings.bodyChars)
                if (body != rawBody) issues += Issue("BODY_TRUNCATED", "Email body content cap applied.", id)
                if (header.invalidDate) issues += Issue("INVALID_DATE", "Missing or invalid Date header; server INTERNALDATE used, or run start if unavailable.", id)
                ParsedMail(id, header.reference, header.sender, header.subject, header.date, body, attachments, issues, header.senderName, header.tabs)
            } finally { if (shared == null && folder.isOpen) folder.close(false) }
        } catch (failure: Throwable) { diagnostic.failed(failure); throw failure }
        finally { diagnostic.close() }
    }
    override suspend fun testSend(accountId: AccountId): ConnectionCheck = withContext(Dispatchers.IO) {
        val diagnostic = AppLog.begin(LogEvent.MAIL_TEST_SEND)
        try {
            val account = repo.get<Account>(accountId.value) ?: throw AppFailure("ACCOUNT_REMOVED", "Account was removed.")
            val transport = session().getTransport("smtp")
            try {
                transport.connect("smtp.gmail.com", 587, account.email, repo.secret(account.credentialRef))
                ConnectionCheck("Send mail login", true, "Required STARTTLS login succeeded. No email was sent.")
            } catch (_: AuthenticationFailedException) { throw AppFailure("MAIL_AUTH", "SMTP App Password rejected. Repair credentials in Accounts.") }
            catch (_: Exception) { throw AppFailure("SMTP_NETWORK", "SMTP login failed. Check your network and Google account policy.", true) }
            finally { runCatching { transport.close() } }
        } catch (failure: Throwable) { diagnostic.failed(failure); throw failure }
        finally { diagnostic.close() }
    }
    override suspend fun send(account: Account, digest: DigestPayload): DeliveryOutcome = withContext(Dispatchers.IO) {
        val diagnostic = AppLog.begin(LogEvent.MAIL_SEND)
        try {
            val session = session()
            val transport = session.getTransport("smtp")
            var submitted = false
            try {
                val message = object : MimeMessage(session) {
                    override fun updateMessageID() { setHeader("Message-ID", digest.mimeId) }
                }.apply {
                    setFrom(InternetAddress(account.email))
                    setRecipient(Message.RecipientType.TO, InternetAddress(digest.snapshot.account.recipient))
                    setSubject(digest.subject, "UTF-8")
                    sentDate = Date()
                    setHeader("X-Gmail-Summarizer", "digest")
                    setHeader("X-Gmail-Summarizer-ID", digest.mimeId.removePrefix("<").substringBefore('@'))
                    setContent(MimeMultipart("alternative").apply {
                        addBodyPart(MimeBodyPart().apply { setText(digest.text, "UTF-8") })
                        addBodyPart(MimeBodyPart().apply { setContent(digest.html, "text/html; charset=UTF-8") })
                    })
                    saveChanges()
                }
                transport.connect("smtp.gmail.com", 587, account.email, repo.secret(account.credentialRef))
                coroutineContext.ensureActive()
                val runId = digest.mimeId.removePrefix("<").substringBefore('@')
                if (repo.dao.run(runId)?.cancelled != false || repo.get<Account>(account.id)?.enabled != true) return@withContext DeliveryOutcome.Rejected
                submitted = true
                transport.sendMessage(message, message.allRecipients)
                DeliveryOutcome.Accepted
            } catch (cancel: kotlinx.coroutines.CancellationException) { if (submitted) DeliveryOutcome.Uncertain else throw cancel }
            catch (_: Exception) { if (submitted) DeliveryOutcome.Uncertain else DeliveryOutcome.Rejected }
            finally { runCatching { transport.close() } }
        } catch (failure: Throwable) { diagnostic.failed(failure); throw failure }
        finally { diagnostic.close() }
    }
    override suspend fun sendNotice(account: Account, subject: String, text: String): Boolean = withContext(Dispatchers.IO) {
        val diagnostic = AppLog.begin(LogEvent.NOTICE_EMAIL)
        try {
            val session = session()
            val transport = session.getTransport("smtp")
            try {
                val message = MimeMessage(session).apply {
                    setFrom(InternetAddress(account.email))
                    setRecipient(Message.RecipientType.TO, InternetAddress(account.email))
                    setSubject(subject, "UTF-8")
                    sentDate = Date()
                    setHeader("X-Gmail-Summarizer", "notice")
                    setText(text, "UTF-8")
                    saveChanges()
                }
                transport.connect("smtp.gmail.com", 587, account.email, repo.secret(account.credentialRef))
                transport.sendMessage(message, message.allRecipients)
                true
            } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
            catch (_: Exception) { false }
            finally { runCatching { transport.close() } }
        } catch (failure: Throwable) { diagnostic.failed(failure); throw failure }
        finally { diagnostic.close() }
    }
    override suspend fun findSent(account: Account, mimeId: String): Boolean = read(account) { store ->
        val diagnostic = AppLog.begin(LogEvent.MAIL_FIND_SENT)
        try {
            val sent = store.defaultFolder.list("*").filterIsInstance<IMAPFolder>().firstOrNull { it.attributes.any { flag -> flag.equals("\\Sent", true) } }
                ?: store.getFolder("[Gmail]/Sent Mail")
            try {
                sent.open(Folder.READ_ONLY)
                sent.search(HeaderTerm("Message-ID", mimeId)).any { it.getHeader("Message-ID")?.any { value -> value.trim() == mimeId } == true && it.getHeader("X-Gmail-Summarizer") != null }
            } finally { if (sent.isOpen) sent.close(false) }
        } catch (failure: Throwable) { diagnostic.failed(failure); throw failure }
        finally { diagnostic.close() }
    }
}
