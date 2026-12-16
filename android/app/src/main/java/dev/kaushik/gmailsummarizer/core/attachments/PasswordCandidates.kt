package dev.kaushik.gmailsummarizer.core.attachments

import dev.kaushik.gmailsummarizer.core.model.PasswordProfile
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

object PasswordCandidates {
    /** Most candidates tried per attachment. Generated templates can pair every filled field, so this is well above the spec's 100. */
    const val MAX_CANDIDATES = 300
    private val placeholder = Regex("\\{([A-Za-z0-9_]+)\\}")
    private fun title(value: String) = value.lowercase(Locale.ROOT).replaceFirstChar { it.uppercase() }
    fun fields(profile: PasswordProfile): Map<String, String> = buildMap {
        profile.fields.forEach { (key, value) ->
            put(key, value)
            put(key.lowercase(Locale.ROOT), value)
            put(key.uppercase(Locale.ROOT), value.uppercase(Locale.ROOT))
            put("${key}_lower", value.lowercase(Locale.ROOT))
            put("${key.lowercase(Locale.ROOT)}_lower", value.lowercase(Locale.ROOT))
            put("${key}_title", title(value)); put("${key.lowercase(Locale.ROOT)}_title", title(value))
        }
        val name = profile.fields["name"].orEmpty().replace(Regex("[^A-Za-z]"), "").take(4)
        put("name4", name); put("NAME4", name.uppercase(Locale.ROOT)); put("name4_lower", name.lowercase(Locale.ROOT)); put("name4_title", title(name))
        val mobile = profile.fields["mobile"].orEmpty().filter(Char::isDigit).takeLast(10)
        put("mobile", mobile); put("mobile_last4", mobile.takeLast(4)); put("mobile_last5", mobile.takeLast(5))
        val rawDob = profile.fields["dob"].orEmpty()
        val date = listOf("dd-MM-uuuu", "dd/MM/uuuu", "uuuu-MM-dd", "ddMMuuuu").firstNotNullOfOrNull {
            runCatching { LocalDate.parse(rawDob, DateTimeFormatter.ofPattern(it).withResolverStyle(ResolverStyle.STRICT)) }.getOrNull()
        }
        if (date != null) mapOf("dob_ddmmyyyy" to "ddMMuuuu", "dob_ddmm" to "ddMM", "dob_ddmmyy" to "ddMMyy", "dob_yyyy" to "uuuu", "dob_mmyy" to "MMyy").forEach { (key, fmt) -> put(key, date.format(DateTimeFormatter.ofPattern(fmt))) }
    }
    private enum class Style { Any, Typed, Upper, Lower, Title }
    private class Form(val token: String, val style: Style)

    private fun text(base: String) = listOf(
        Form("{$base}", Style.Typed), Form("{${base.uppercase(Locale.ROOT)}}", Style.Upper),
        Form("{${base}_lower}", Style.Lower), Form("{${base}_title}", Style.Title)
    )

    /** Every placeholder form a field can take: as typed, UPPER, lower and Title, or each date/number format. */
    private fun forms(key: String): List<Form> = when (key) {
        "name" -> text("name4") + text("name")
        "dob" -> listOf("dob_ddmmyyyy", "dob_ddmmyy", "dob_ddmm", "dob_mmyy", "dob_yyyy").map { Form("{$it}", Style.Any) }
        "mobile" -> listOf("mobile", "mobile_last5", "mobile_last4").map { Form("{$it}", Style.Any) }
        "aadhaar_last4", "account_last4" -> listOf(Form("{$key}", Style.Any))
        else -> text(key)
    }

    private fun together(a: Form, b: Form) = a.style == Style.Any || b.style == Style.Any || a.style == b.style

    /**
     * Adds every template that uses [key]: each of its forms alone, then each pairing with a form of
     * another [filled] field, in both orders. Two text fields only pair in the same case style, so
     * the list stays usable. Existing templates keep their place and are never duplicated; new
     * single-field templates go after the last single-placeholder one, so all singles are tried before pairs.
     */
    fun withTemplatesFor(templates: List<String>, filled: Collection<String>, key: String): List<String> {
        val mine = forms(key)
        val others = filled.filter { it != key }.distinct().flatMap(::forms)
        val at = templates.indexOfLast { singleToken.matches(it) } + 1
        val merged = templates.take(at) + mine.map { it.token }.filterNot(templates::contains) + templates.drop(at)
        val pairs = others.flatMap { o -> mine.filter { together(o, it) }.flatMap { m -> listOf(o.token + m.token, m.token + o.token) } }
        return merged + pairs.filterNot(merged::contains).distinct()
    }

    /** Drops templates that reference any form of a removed custom field. */
    fun withoutTemplatesFor(templates: List<String>, key: String): List<String> {
        val names = forms(key).map { it.token.trim('{', '}') }.toSet()
        return templates.filterNot { t -> placeholder.findAll(t).any { it.groupValues[1] in names } }
    }

    private val singleToken = Regex("\\{[A-Za-z0-9_]+\\}")

    fun generate(profile: PasswordProfile?, sender: String, filename: String): List<String> {
        if (profile == null) return emptyList()
        val values = fields(profile)
        fun expand(template: String): String? {
            if (placeholder.findAll(template).any { values[it.groupValues[1]].isNullOrEmpty() }) return null
            val expanded = placeholder.replace(template) { values[it.groupValues[1]].orEmpty() }
            return expanded.takeUnless { '{' in it || '}' in it || it.isEmpty() }
        }
        return buildList {
            profile.rules.filter { it.match.isNotBlank() && "$sender $filename".contains(it.match, true) }.forEach { rule ->
                addAll(rule.literals); addAll(rule.templates.mapNotNull(::expand))
            }
            addAll(profile.literals); addAll(profile.templates.mapNotNull(::expand))
        }.filter { it.isNotEmpty() }.distinct().take(MAX_CANDIDATES)
    }
}
