# Skill Search Everywhere

IntelliJ plugin that adds an `AI Skills` contributor to Search Everywhere.

The contributor:

- contributes results into the global Search Everywhere results set
- exposes a dedicated `AI Skills` tab by returning `isShownInSeparateTab() = true`
- scans common local skill locations for both Codex and Claude Code
- opens the matching `SKILL.md` file when a result is selected

Scanned locations:

- project `.agents/skills`
- ancestor `.agents/skills`
- project `.claude/skills`
- `~/.agents/skills`
- `~/.claude/skills`
- `/etc/codex/skills`

Metadata support:

- Codex: `SKILL.md` frontmatter plus optional `agents/openai.yaml`
- Claude Code: `SKILL.md` frontmatter
