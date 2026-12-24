# FilesAcross

Project for https://filesacross.com (earlier name: docsharevault). No application code yet: the stack is decided during BMAD planning, not assumed.

## BMAD

- BMAD Method v6 is installed in `_bmad/`. Its skills are in `.agents/skills/` (Grok Build, Cursor) and `.claude/skills/` (Claude Code).
- Planning documents go in `_bmad-output/planning-artifacts/`, story and sprint files in `_bmad-output/implementation-artifacts/`, long-lived project knowledge in `docs/`.
- `_bmad-output/` is ignored here and is its own Git repository, `filesacross-planning` (private). Commit planning, story and sprint files there, never here. `docs/` is public.
- Use the `bmad-help` skill to find the next step.
- Do not edit `_bmad/config.toml` or installed skills by hand; the installer overwrites them. Put overrides in `_bmad/custom/`.

## Rules

- This repository is public. Never commit secrets, credentials, customer data or private business information, including in planning documents.
