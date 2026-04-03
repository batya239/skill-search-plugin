package dmitry.batkovich

import com.intellij.icons.AllIcons
import com.intellij.ide.actions.searcheverywhere.SearchEverywhereContributor
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.SimpleTextAttributes
import com.intellij.util.Processor
import java.util.Locale
import javax.swing.JList
import javax.swing.ListCellRenderer

class AiSkillSearchContributor(
    private val project: Project,
) : SearchEverywhereContributor<AgentSkill> {
    private val renderer = SkillRenderer()

    override fun getSearchProviderId(): String = "ai.skills"

    override fun getGroupName(): String = "AI Skills"

    override fun getFullGroupName(): String = "AI Agent Skills"

    override fun getSortWeight(): Int = 275

    override fun showInFindResults(): Boolean = true

    override fun isShownInSeparateTab(): Boolean = true

    override fun isEmptyPatternSupported(): Boolean = true

    override fun getAdvertisement(): String =
        "Search Codex and Claude skill folders from project, user, and system locations"

    override fun fetchElements(
        pattern: String,
        progressIndicator: ProgressIndicator,
        consumer: Processor<in AgentSkill>,
    ) {
        val skills = project.service<SkillCatalogService>().skills()
        val matches = skills
            .asSequence()
            .filter { it.matches(pattern) }
            .sortedWith(compareByDescending<AgentSkill> { score(it, pattern) }.thenBy { it.displayName.lowercase(Locale.ROOT) })

        for (skill in matches) {
            progressIndicator.checkCanceled()
            if (!consumer.process(skill)) {
                return
            }
        }
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun getElementPriority(element: AgentSkill, searchPattern: String): Int = score(element, searchPattern)

    override fun processSelectedItem(item: AgentSkill, modifiers: Int, searchText: String): Boolean {
        val virtualFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(item.skillFile) ?: return false
        ApplicationManager.getApplication().invokeLater {
            if (!project.isDisposed) {
                FileEditorManager.getInstance(project).openFile(virtualFile, true)
            }
        }
        return true
    }

    override fun getElementsRenderer(): ListCellRenderer<in AgentSkill> = renderer

    override fun getItemDescription(item: AgentSkill): String =
        "${item.provider.label} | ${item.scope.label} | ${item.skillFile}"

    private fun score(skill: AgentSkill, pattern: String): Int {
        val query = pattern.trim()
        if (query.isBlank()) {
            return skill.scope.priority * 10 + skill.provider.priority
        }

        val normalized = query.lowercase(Locale.ROOT)
        var score = skill.scope.priority * 10 + skill.provider.priority

        score += when {
            skill.displayNameLower == normalized -> 1_000
            skill.machineNameLower == normalized -> 950
            skill.displayNameLower.startsWith(normalized) -> 850
            skill.machineNameLower.startsWith(normalized) -> 800
            else -> 0
        }

        tokenize(normalized).forEach { token ->
            score += when {
                skill.displayNameLower.contains(token) -> 120
                skill.machineNameLower.contains(token) -> 100
                skill.descriptionLower.contains(token) -> 70
                skill.searchableText.contains(token) -> 40
                else -> 0
            }
        }

        return score
    }

    private fun tokenize(pattern: String): List<String> =
        pattern.split(Regex("[^a-z0-9]+")).filter(String::isNotBlank)

    private class SkillRenderer : ColoredListCellRenderer<AgentSkill>() {
        override fun customizeCellRenderer(
            list: JList<out AgentSkill>,
            value: AgentSkill?,
            index: Int,
            selected: Boolean,
            hasFocus: Boolean,
        ) {
            if (value == null) {
                return
            }

            icon = AllIcons.FileTypes.Text
            append(value.displayName, SimpleTextAttributes.REGULAR_ATTRIBUTES)

            if (value.machineName != value.displayName) {
                append(" (${value.machineName})", SimpleTextAttributes.GRAYED_ATTRIBUTES)
            }

            append("  ${value.provider.label}", SimpleTextAttributes.GRAY_ATTRIBUTES)
            append("  ${value.scope.label}", SimpleTextAttributes.GRAY_ATTRIBUTES)

            val summary = buildList {
                if (value.description.isNotBlank()) {
                    add(value.description)
                }
                add(value.skillDir.toString())
            }.joinToString(" | ")

            append("  ${truncate(summary, 120)}", SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES)
        }

        private fun truncate(text: String, maxLength: Int): String =
            if (text.length <= maxLength) text else text.take(maxLength - 1) + "..."
    }
}
