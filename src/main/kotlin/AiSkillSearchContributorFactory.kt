package dmitry.batkovich

import com.intellij.ide.actions.searcheverywhere.SearchEverywhereContributor
import com.intellij.ide.actions.searcheverywhere.SearchEverywhereContributorFactory
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager

class AiSkillSearchContributorFactory : SearchEverywhereContributorFactory<AgentSkill> {
    override fun createContributor(initEvent: AnActionEvent): SearchEverywhereContributor<AgentSkill> {
        val project = initEvent.project ?: ProjectManager.getInstance().defaultProject
        return AiSkillSearchContributor(project)
    }

    override fun isAvailable(project: Project): Boolean = true
}
