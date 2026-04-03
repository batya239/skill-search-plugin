package dmitry.batkovich

import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.ArrayDeque
import java.util.Locale
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.readText

@Service(Service.Level.PROJECT)
class SkillCatalogService(
    private val project: Project,
) {
    @Volatile
    private var snapshot = SkillSnapshot.EMPTY

    fun skills(): List<AgentSkill> {
        val cached = snapshot
        val now = System.currentTimeMillis()
        if (now - cached.timestampMillis <= CACHE_TTL_MILLIS) {
            return cached.skills
        }

        synchronized(this) {
            val refreshed = snapshot
            if (now - refreshed.timestampMillis <= CACHE_TTL_MILLIS) {
                return refreshed.skills
            }

            val loaded = loadSkills()
            snapshot = SkillSnapshot(now, loaded)
            return loaded
        }
    }

    private fun loadSkills(): List<AgentSkill> {
        val skills = linkedMapOf<Path, AgentSkill>()
        skillRoots().forEach { root ->
            scanSkills(root).forEach { skill ->
                skills[skill.skillFile.normalize()] = skill
            }
        }
        return skills.values.sortedBy { it.displayName.lowercase(Locale.ROOT) }
    }

    private fun skillRoots(): List<SkillRoot> {
        val roots = linkedSetOf<SkillRoot>()

        val basePath = project.basePath?.let { Paths.get(it) }
        if (basePath != null) {
            roots += SkillRoot(basePath.resolve(".agents/skills"), SkillProvider.CODEX, SkillScope.PROJECT)
            roots += SkillRoot(basePath.resolve(".claude/skills"), SkillProvider.CLAUDE, SkillScope.PROJECT)

            var current: Path? = basePath.parent
            while (current != null) {
                roots += SkillRoot(current.resolve(".agents/skills"), SkillProvider.CODEX, SkillScope.ANCESTOR)
                current = current.parent
            }
        }

        val userHome = System.getProperty("user.home")?.takeIf { it.isNotBlank() }?.let(Paths::get)
        if (userHome != null) {
            roots += SkillRoot(userHome.resolve(".agents/skills"), SkillProvider.CODEX, SkillScope.USER)
            roots += SkillRoot(userHome.resolve(".claude/skills"), SkillProvider.CLAUDE, SkillScope.USER)
        }

        roots += SkillRoot(Paths.get("/etc/codex/skills"), SkillProvider.CODEX, SkillScope.SYSTEM)

        return roots.filter { it.path.exists() && it.path.isDirectory() }
    }

    private fun scanSkills(root: SkillRoot): List<AgentSkill> {
        val results = mutableListOf<AgentSkill>()

        try {
            Files.list(root.path).use { children ->
                children
                    .filter { it.isDirectory() }
                    .sorted()
                    .forEach { directory ->
                        parseSkill(directory, root)?.let(results::add)
                    }
            }
        } catch (_: IOException) {
            return emptyList()
        }

        return results
    }

    private fun parseSkill(skillDir: Path, root: SkillRoot): AgentSkill? {
        val skillFile = skillDir.resolve("SKILL.md")
        if (!skillFile.isRegularFile()) {
            return null
        }

        return try {
            val skillText = skillFile.readText()
            val frontMatter = parseFrontMatter(skillText)
            val body = removeFrontMatter(skillText)
            val openAiMetadata = root.provider.openAiMetadata(skillDir)
            val displayName = root.provider.displayName(frontMatter, openAiMetadata, skillDir, body)
            val machineName = frontMatter["name"].orEmpty().ifBlank { skillDir.name }
            val description = root.provider.description(frontMatter, openAiMetadata, body)

            AgentSkill(
                provider = root.provider,
                scope = root.scope,
                displayName = displayName,
                machineName = machineName,
                description = description,
                skillDir = skillDir,
                skillFile = skillFile,
                searchableText = buildString {
                    append(displayName)
                    append('\n')
                    append(machineName)
                    append('\n')
                    append(description)
                    append('\n')
                    append(root.provider.label)
                    append('\n')
                    append(root.scope.label)
                    append('\n')
                    append(skillDir)
                    append('\n')
                    append(skillFile)
                }.lowercase(Locale.ROOT),
            )
        } catch (_: IOException) {
            null
        }
    }

    private fun parseFrontMatter(markdown: String): Map<String, String> {
        val lines = markdown.lines()
        if (lines.firstOrNull()?.trim() != "---") {
            return emptyMap()
        }

        var endIndex = 1
        while (endIndex < lines.size && lines[endIndex].trim() != "---") {
            endIndex++
        }

        if (endIndex >= lines.size) {
            return emptyMap()
        }

        return parseSimpleYaml(lines.subList(1, endIndex))
    }

    private fun removeFrontMatter(markdown: String): String {
        val lines = markdown.lines()
        if (lines.firstOrNull()?.trim() != "---") {
            return markdown
        }

        var endIndex = 1
        while (endIndex < lines.size && lines[endIndex].trim() != "---") {
            endIndex++
        }

        return if (endIndex >= lines.size) markdown else lines.drop(endIndex + 1).joinToString("\n")
    }

    private fun parseSimpleYaml(lines: List<String>): Map<String, String> {
        val values = linkedMapOf<String, String>()
        val scopes = ArrayDeque<YamlScope>()
        var index = 0

        while (index < lines.size) {
            val rawLine = lines[index]
            val trimmed = rawLine.trim()
            if (trimmed.isBlank() || trimmed.startsWith("#") || trimmed.startsWith("- ")) {
                index++
                continue
            }

            val indent = rawLine.indexOfFirst { !it.isWhitespace() }.let { if (it >= 0) it else rawLine.length }
            while (scopes.isNotEmpty() && indent <= scopes.last().indent) {
                scopes.removeLast()
            }

            val separator = trimmed.indexOf(':')
            if (separator <= 0) {
                index++
                continue
            }

            val key = trimmed.substring(0, separator).trim()
            val rawValue = trimmed.substring(separator + 1).trim()
            val path = buildString {
                if (scopes.isNotEmpty()) {
                    append(scopes.last().path)
                    append('.')
                }
                append(key)
            }

            when {
                rawValue.isEmpty() -> scopes.addLast(YamlScope(indent, path))
                rawValue == "|" || rawValue == ">" -> {
                    val folded = mutableListOf<String>()
                    index++
                    while (index < lines.size) {
                        val blockLine = lines[index]
                        val blockTrimmed = blockLine.trim()
                        val blockIndent = blockLine.indexOfFirst { !it.isWhitespace() }
                            .let { if (it >= 0) it else blockLine.length }

                        if (blockTrimmed.isNotEmpty() && blockIndent <= indent) {
                            index--
                            break
                        }

                        folded += blockLine.trim()
                        index++
                    }
                    values[path] = folded.filter { it.isNotBlank() }.joinToString(if (rawValue == "|") "\n" else " ")
                }
                else -> values[path] = normalizeYamlValue(rawValue)
            }

            index++
        }

        return values
    }

    private fun normalizeYamlValue(value: String): String {
        val trimmed = value.trim()
        return if (trimmed.length >= 2 && trimmed.first() == trimmed.last() && trimmed.first() in setOf('"', '\'')) {
            trimmed.substring(1, trimmed.length - 1)
        } else {
            trimmed
        }
    }

    private fun SkillProvider.openAiMetadata(skillDir: Path): Map<String, String> {
        if (this != SkillProvider.CODEX) {
            return emptyMap()
        }

        val metadataPath = skillDir.resolve("agents/openai.yaml")
        if (!metadataPath.isRegularFile()) {
            return emptyMap()
        }

        return try {
            parseSimpleYaml(metadataPath.readText().lines())
        } catch (_: IOException) {
            emptyMap()
        }
    }

    private fun SkillProvider.displayName(
        frontMatter: Map<String, String>,
        openAiMetadata: Map<String, String>,
        skillDir: Path,
        body: String,
    ): String {
        return when (this) {
            SkillProvider.CODEX -> openAiMetadata["interface.display_name"]
                ?: frontMatter["name"]
                ?: extractHeading(body)
                ?: skillDir.name

            SkillProvider.CLAUDE -> frontMatter["name"]
                ?: extractHeading(body)
                ?: skillDir.name
        }
    }

    private fun SkillProvider.description(
        frontMatter: Map<String, String>,
        openAiMetadata: Map<String, String>,
        body: String,
    ): String {
        return when (this) {
            SkillProvider.CODEX -> openAiMetadata["interface.short_description"]
                ?: frontMatter["description"]
                ?: extractFirstParagraph(body)
                ?: ""

            SkillProvider.CLAUDE -> frontMatter["description"]
                ?: extractFirstParagraph(body)
                ?: ""
        }
    }

    private fun extractHeading(markdownBody: String): String? =
        Regex("^#\\s+(.+)$", RegexOption.MULTILINE)
            .find(markdownBody)
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
            ?.takeIf(String::isNotBlank)

    private fun extractFirstParagraph(markdownBody: String): String? =
        markdownBody
            .lineSequence()
            .map(String::trim)
            .dropWhile { it.isBlank() || it.startsWith("#") }
            .takeWhile { it.isNotBlank() }
            .joinToString(" ")
            .ifBlank { null }

    private data class SkillSnapshot(
        val timestampMillis: Long,
        val skills: List<AgentSkill>,
    ) {
        companion object {
            val EMPTY = SkillSnapshot(0L, emptyList())
        }
    }

    private data class SkillRoot(
        val path: Path,
        val provider: SkillProvider,
        val scope: SkillScope,
    )

    private data class YamlScope(
        val indent: Int,
        val path: String,
    )

    private companion object {
        private const val CACHE_TTL_MILLIS = 5_000L
    }
}

data class AgentSkill(
    val provider: SkillProvider,
    val scope: SkillScope,
    val displayName: String,
    val machineName: String,
    val description: String,
    val skillDir: Path,
    val skillFile: Path,
    val searchableText: String,
) {
    val displayNameLower: String = displayName.lowercase(Locale.ROOT)
    val machineNameLower: String = machineName.lowercase(Locale.ROOT)
    val descriptionLower: String = description.lowercase(Locale.ROOT)

    fun matches(pattern: String): Boolean {
        val normalized = pattern.trim().lowercase(Locale.ROOT)
        if (normalized.isBlank()) {
            return true
        }

        val tokens = normalized.split(Regex("[^a-z0-9]+")).filter(String::isNotBlank)
        return tokens.all { searchableText.contains(it) }
    }
}

enum class SkillProvider(
    val label: String,
    val priority: Int,
) {
    CODEX("Codex", 2),
    CLAUDE("Claude", 1),
}

enum class SkillScope(
    val label: String,
    val priority: Int,
) {
    PROJECT("project", 4),
    USER("user", 3),
    ANCESTOR("ancestor", 2),
    SYSTEM("system", 1),
}
