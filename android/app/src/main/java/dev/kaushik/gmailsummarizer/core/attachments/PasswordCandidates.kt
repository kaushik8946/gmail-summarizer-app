package dev.kaushik.gmailsummarizer.core.attachments

import dev.kaushik.gmailsummarizer.core.model.PasswordProfile
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

object PasswordCandidates {
    private val placeholder = Regex("\\{([A-Za-z0-9_]+)\\}")
    fun fields(profile: PasswordProfile): Map<String, String> = buildMap {
        profile.fields.forEach { (key, value) ->
            put(key, value)
            put(key.lowercase(Locale.ROOT), value)
            put(key.uppercase(Locale.ROOT), value.uppercase(Locale.ROOT))
            put("${key}_lower", value.lowercase(Locale.ROOT))
            put("${key.lowercase(Locale.ROOT)}_lower", value.lowercase(Locale.ROOT))
        }
        val name = profile.fields["name"].orEmpty().replace(Regex("[^A-Za-z]"), "").take(4)
        put("name4", name); put("NAME4", name.uppercase(Locale.ROOT)); put("name4_lower", name.lowercase(Locale.ROOT))
        val mobile = profile.fields["mobile"].orEmpty().filter(Char::isDigit).takeLast(10)
        put("mobile", mobile); put("mobile_last4", mobile.takeLast(4)); put("mobile_last5", mobile.takeLast(5))
        val rawDob = profile.fields["dob"].orEmpty()
        val date = listOf("dd-MM-uuuu", "dd/MM/uuuu", "uuuu-MM-dd", "ddMMuuuu").firstNotNullOfOrNull {
            runCatching { LocalDate.parse(rawDob, DateTimeFormatter.ofPattern(it).withResolverStyle(ResolverStyle.STRICT)) }.getOrNull()
        }
        if (date != null) mapOf("dob_ddmmyyyy" to "ddMMuuuu", "dob_ddmm" to "ddMM", "dob_ddmmyy" to "ddMMyy", "dob_yyyy" to "uuuu", "dob_mmyy" to "MMyy").forEach { (key, fmt) -> put(key, date.format(DateTimeFormatter.ofPattern(fmt))) }
    }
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
        }.filter { it.isNotEmpty() }.distinct().take(100)
    }
}
