# YouTrack drafts: `.indexignore` / file-based exclusion

**Posted 2026-12-06:** Draft 1 (updated for 0.2.0) as [a comment on IJPL-252267](https://youtrack.jetbrains.com/issue/IJPL-252267#focus=Comments-27-14761713), followed by [a link to the implementation PR](https://youtrack.jetbrains.com/issue/IJPL-252267#focus=Comments-27-14761719), [JetBrains/intellij-community#3804](https://github.com/JetBrains/intellij-community/pull/3804). Drafts 2 and 3 are not posted.

Checked 2026-12-06 with the YouTrack REST API
(`/api/issues/<id>`) and intellij-community `master` at commit `8e82b1ae50c4`.

## Status of the related issues

| Old ID | Current ID | Title | State | Notes |
|---|---|---|---|---|
| IDEA-140714 | [IJPL-72975](https://youtrack.jetbrains.com/issue/IJPL-72975) | Add ignored folders to excluded folders of project from .gitignore for git-enabled projects | **Fixed**, "Available in: 2025.1", 233 votes | See below |
| IDEA-127753 | [IJPL-9294](https://youtrack.jetbrains.com/issue/IJPL-9294) | Ability to exclude files from indexing in a path by their names (full paths) or by pattern | **Fixed** (2017) | Per the assignee's comment (2017-05-26), 2017.2 added the per-module *Exclude files* name pattern field |
| IDEA-150784 | [IJPL-8363](https://youtrack.jetbrains.com/issue/IJPL-8363) | Ability to have default Excluded Folders (not per-project) | **Open**, 125 votes | Subsystems: Indexing, Project Settings, Workspace Model |
| — | [IJPL-252267](https://youtrack.jetbrains.com/issue/IJPL-252267) | Support .analysisignore files (module-independent way to exclude directories from indexing) | **Open**, Feature, Workspace Model | Assigned. Being implemented in `master` now |

How IJPL-72975 was fixed:
- The oldest commit of `IgnoredToExcludedSynchronizer.kt` is "vcs-ignore: ability to mark ignored directories as excluded
  (IDEA-140714)", dated 2019-05-20. A 2020-10-24 comment describes a notification in `.gitignore` that offers to exclude ignored
  folders. A 2024-08-10 JetBrains comment describes the *Check Ignored but not Excluded Directories* action and a Find in Files
  scope that leaves out ignored files.
- Registry keys (in `platform/util/resources/misc/registry.properties`, both `true` by default):
  `vcs.enable.add.ignored.directories.to.exclude` and `vcs.propose.add.ignored.directories.to.exclude`. The task mentioned
  "a registry option since 2019.3". The keys exist, but I did not confirm which release first had them.
- 2025.1: the checkbox *Settings → Version Control → Git → "Automatically exclude ignored directories from the analysis"*
  (`VcsConfiguration.MARK_IGNORED_AS_EXCLUDED`, default `false`). `VcsConfiguration` is stored in `workspace.xml`, so each user must
  turn it on. A comment by `shalupov` on the ticket (2025-02-06) points this out.
- The exclusions are still written with `ContentEntry.addExcludeFolder` (`IgnoredToExcludedSynchronizer.markIgnoredAsExcluded`
  → `MarkRootsManager.modifyRoots`), so they end up in `.iml`. This is the same problem the plugin has.

**Key finding: JetBrains is already building this feature as `.analysisignore` (IJPL-252267).** The ticket asks for "a plain-text
`ide.exclude` file, with the same idea as .gitignore"; the file was later named `.analysisignore`. Its reasons are `.iml` churn, exclusions that sometimes get lost, and build systems without
modules. The code is in `platform/lang-impl/src/com/intellij/ide/analysisignore/` (commits from 2026-09-09 to 2026-11-28). It is
enabled by default on `master` (registry key `ide.analysisignore.file.enabled`). On the `263` branch the key defaults to `false`.
So a separate `.indexignore` request would probably be closed as a duplicate. The drafts below add to IJPL-252267 instead.

---

## Draft 1 (primary): comment on IJPL-252267

> I maintain a small plugin that does this today on 2025.3+: https://github.com/seunggabi/jetbrains-index-ignore. It reads a
> project-root `.indexignore` in `.gitignore` syntax and turns the matched folders into excluded folders. The plugin does that
> through `ContentEntry.addExcludeFolder`, so it changes `.iml` files. That is exactly the problem this ticket solves, so
> I'd much rather see `.analysisignore` ship. Some feedback from using the plugin:
>
> 1. **AI agent and tool folders.** `.claude/`, `.omc/`, `.cursor/`, `.aider*` and similar folders are now in many repositories.
>    They hold generated plans, logs and copies of source, and they fill up Find in Files, Go to File and the index. Please consider
>    adding them (and `coverage`, `.turbo`, `.nuxt`) to `AnalysisIgnoreDefaults`, or at least document them as typical entries.
> 2. **Negation (`!`).** `AnalysisIgnorePattern` rejects `!`, character classes (`[a-z]`) and escapes. The plugin supports them,
>    for example `/data/*/` plus `!/data/keep/` to keep one generated folder indexed. Following Git's semantics fully would make
>    `.gitignore` lines easy to copy.
> 3. **Defaults that hurt navigation.** `AnalysisIgnoreDefaults` excludes `node_modules`, `.venv`, `/out/` and `/target/` by default.
>    The plugin deliberately never suggests these: JS/TS navigation needs `node_modules`, the Python SDK often lives in `.venv`,
>    and generated sources sit under `out`/`target`. Gradle and Maven already exclude their own output. It may be worth checking
>    that the defaults don't hide these from resolve in WebStorm or PyCharm setups.
> 4. **Existing exclusions.** Please keep the module exclusions that already exist in `.iml` files (made by hand or by build tools)
>    working alongside the file. Removing a line from the file should never re-include something excluded elsewhere.
> 5. **Name.** The ticket asks whether a more descriptive name would be better. I chose `.indexignore` because it says what the
>    file affects. If `.analysisignore` stays, a short note in the docs comparing it with *Ignored Files and Folders* would help.
>
> I'm happy to help with tests or patches if any part of this is open to contributions.

## Draft 2: short comment on IJPL-72975 (closed, optional)

> For anyone who finds this ticket: the 2025.1 option ("Automatically exclude ignored directories from the analysis") is stored per
> user in `workspace.xml`, and it writes the exclusions into `.iml`. A module-independent, file-based approach is now tracked in
> IJPL-252267 (`.analysisignore`). Until then, https://github.com/seunggabi/jetbrains-index-ignore applies a project-root
> `.indexignore` (gitignore syntax) automatically.

---

## Draft 3 (fallback only): standalone feature request

Post this only if JetBrains asks for a separate ticket, for example for one of the gaps in Draft 1.

**Title:** Project-level ignore file (`.gitignore` syntax) applied as exclusions without modifying `.iml`

**Body:**

> **Problem.** Folders made by tools, such as AI agent folders (`.claude`, `.omc`), caches, `dist` and `coverage`, get into
> indexing, Find in Files and Go to File. Today there are three ways to exclude them, and each has a drawback. *Ignored Files and
> Folders* is global and matches by name only. Module *Exclude files* patterns apply per module. *Mark Directory as → Excluded*
> works one folder at a time and is stored in `.iml`/`.idea`. None of them is a file in the repository that the team shares.
>
> **Proposal.** A `.indexignore` file (name open for discussion) in the project root, in `.gitignore` syntax: `#`, a trailing `/`,
> anchoring with `/`, `*`, `?`, `**`, `[...]`, `!` and escapes. Matching folders are excluded for the project, exactly as with
> *Mark Directory as → Excluded*.
>
> **Behaviour.**
> - It applies automatically: on project open, when the file changes (editor or disk), and when a matching folder appears.
> - It never changes exclusions made by hand, by build tools, or by *Ignored Files and Folders*.
> - Nothing is written to `.iml` or `.idea`, so the file is the only source of truth and VCS sees no changes.
> - Removing a line includes those folders again on the next update.
>
> **Use cases.** A team shares exclusions through the repository. A monorepo with many `target/` or `dist/` folders. AI agent
> workspaces. A project opened without `.idea`, such as a fresh clone or a dev container.
>
> **Prior art.** The plugin https://github.com/seunggabi/jetbrains-index-ignore (2025.3+). Related: IJPL-72975, IJPL-9294,
> IJPL-8363, IJPL-252267.
>
> **Open questions.** Folders only, or files too? Nested files in subfolders? How should the file interact with build-tool
> reimport? Should `.gitignore` lines be imported or suggested?

## Open questions before posting

- Is `.analysisignore` planned to ship enabled by default in a release, and which one? The registry default is `true` on `master`
  and `false` on `263`. I have not named a release version here.
- Is IJPL-252267 open to community patches? It has no tags (`patch_welcome` is not set, checked via the API).
- *Mark as Excluded* already writes a line to `.analysisignore` on `master` (`AnalysisIgnoreExclusionContributor.kt`), so this
  draft does not ask for that.
