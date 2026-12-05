# Platform design: file-based exclusion in intellij-community

Draft. Do not open a PR. Sources: intellij-community `master` at commit `8e82b1ae50c4` (2026-12-05), plus branch `263`.
Links use `https://github.com/JetBrains/intellij-community/blob/8e82b1ae50c409995de76b4a6e943fc372ea29fa/<path>`.

## 0. The platform already has this: `.analysisignore` (IJPL-252267)

`platform/lang-impl/src/com/intellij/ide/analysisignore/` (~2,000 lines, 23 commits from 2026-09-09 to 2026-11-28; ticket assignee
Ilya Korennoy) already does what `.indexignore` does, and does it the way a platform feature should:

| Piece | File | What it does |
|---|---|---|
| Entity | `AnalysisIgnoreEntity.kt` | Workspace entity `{ baseDir: VirtualFileUrl, patterns: List<String> }` per file. Sources are `AnalysisIgnoreEntitySource` and `AnalysisIgnoreDefaultEntitySource`. Both are in memory and written to no `.iml` |
| EP | `AnalysisIgnoreWorkspaceFileIndexContributor.kt` | `WorkspaceFileIndexContributor<AnalysisIgnoreEntity>`. A literal path becomes `registerExcludedRoot(url, directoryOnly, entity)`. Wildcards become `registerUnscopedExclusionCondition(baseDir, matcher, entity)` |
| Reading | `AnalysisIgnoreFileReader.kt`, `AnalysisIgnoreService.kt` | Reads the file and calls `WorkspaceModel.update(...)` from a coroutine queue |
| VFS | `AnalysisIgnoreVfsListener.kt` (`vfs.asyncListenerBackgroundable`), `AnalysisIgnoreDocumentListener.kt` | Handles the file being created, changed or deleted on disk, and unsaved edits |
| Startup | `AnalysisIgnoreStartupActivity.kt` | Creates the default entities for each project root |
| Syntax | `AnalysisIgnorePattern.kt`, `lang/*` | gitignore-like: `#`, trailing `/`, anchoring, `*`, `?`, `**`. **Rejects** `!` negation, `[...]` and `\` escapes. File type, highlighter, commenter |
| Defaults | `AnalysisIgnoreDefaults.kt`, `...DefaultsConfigurable.kt` | Built-in names (`node_modules`, `.venv`, `.next`, `__pycache__`, `/dist/`, `/target/` ...). Editable in Settings |
| Exclude action | `AnalysisIgnoreExclusionContributor.kt`, `AnalysisIgnoreFileWriter.kt` | *Mark as Excluded* adds a line to `.analysisignore`; *Cancel Exclusion* opens the line that excludes the item |
| Flags | `intellij.platform.lang.impl.xml` | `ide.analysisignore.file.enabled` and `ide.analysisignore.defaults.enabled`, both restart-required. `true` on `master`; the file flag is `false` on `263` |
| Tests | `platform/lang-impl/testSources/com/intellij/ide/analysisignore/` | `AnalysisIgnorePatternTest`, `AnalysisIgnoreReindexTest`, `AnalysisIgnoreUsagesCollectorTest` |

Nested files are supported: any directory can hold one, and its paths are relative to that directory. Exclusion is
project-wide and not tied to a module.

**So the right PR is not a new `.indexignore` implementation.** At most it would be a small change to this package, agreed on
IJPL-252267 first (see section 4).

## 1. Which extension point to use

| Candidate | Status (`master`) | Excludes? | Writes `.iml`? | Verdict |
|---|---|---|---|---|
| `ContentEntry.addExcludeFolder` / `ModuleRootModificationUtil` (what the plugin and `IgnoredToExcludedSynchronizer` use) | public | yes | **yes** | This is the problem being solved |
| `ContentEntry.addExcludePattern` → `ContentRootEntity.excludedPatterns` → `registrar.registerExclusionPatterns` in `ContentRootFileIndexContributor` (`workspaceModel/core/fileIndex/impl/moduleRootContributors.kt`) | public | names only, per content root | yes (`<excludePattern>`) | Matches names only, not paths; one module at a time |
| `DirectoryIndexExcludePolicy` (EP `com.intellij.directoryIndexExcludePolicy`, `platform/projectModel-impl/src/com/intellij/openapi/roots/impl/DirectoryIndexExcludePolicy.java`) | `@OverrideOnly`; javadoc says "**legacy API; prefer WorkspaceFileIndexContributor**". `getExcludeRootsForModule` / `getExcludeSdkRootsStrategy` are deprecated for removal | yes, by URL (also for paths that don't exist yet) | no | Not incremental: `NonIncrementalContributors.kt` rebuilds all of it after each roots change (`ProjectRootManagerComponent.fireRootsChangedEvent` → `resetCustomContributors()`). `platform-tests/.../ListOfExistingDirectoryIndexExcludePoliciesInCommunity.kt` says: "don't add new ones in intellij monorepo sources". **Rejected for the platform. Usable for a third-party plugin** |
| `WorkspaceFileIndexContributor` (EP `com.intellij.workspaceModel.fileIndexContributor`, `platform/projectModel-impl/src/com/intellij/workspaceModel/core/fileIndex/WorkspaceFileIndexContributor.kt`) + own `WorkspaceEntity` | `@OverrideOnly`, the API the platform recommends. Public registrar methods: `registerExcludedRoot(url, entity)`, `registerExclusionPatterns`, `registerExclusionCondition`. The `directoryOnly` overload and `registerUnscopedExclusionCondition` are **`@ApiStatus.Internal`** | yes | no (entity source not persisted) | Incremental, updated per entity. **Recommended**, and it is what `.analysisignore` uses |
| `IndexableSetContributor` (EP `com.intellij.indexedRootsProvider`, `platform/indexing-api/.../IndexableSetContributor.java`) | `@OverrideOnly`; `acceptFile` is `@Experimental` | **no**, it only *adds* roots to index | — | Wrong direction (in `WorkspaceFileKind` terms this is `CUSTOM`) |
| `CompilerModuleExtension.isExcludeOutput` (`platform/projectModel-api/.../CompilerModuleExtension.java`) | public | only the module's compiler output | yes | Not relevant beyond output folders |

Effect of being excluded through the workspace file index. This is inference from `WorkspaceFileKind`, not tested: the folder
leaves `CONTENT`, so it is not indexed and not in the *Project Files* scope (Find in Files, Go to File). It stays in the Project
view with the usual excluded marker, the same as *Mark Directory as → Excluded*.

## 2. Design (only if JetBrains wants something `.analysisignore` lacks)

Follow the existing package instead of building a parallel one:

1. **Where the file is read:** `AnalysisIgnoreService`. It receives VFS events (`AsyncFileListener`, background) and document
   events, then calls `WorkspaceModel.update` on a queue.
2. **Rescanning** (inference from the `WorkspaceFileIndexContributor` docs; I did not read the reindexing code): changing an
   entity makes the workspace file index call the contributor again for that entity only. Indexing then reacts to the changed
   file sets, so no `makeRootsChange(TOTAL_RESCAN)` should be needed, unlike with `DirectoryIndexExcludePolicy`.
3. **Possible deltas** (each one needs a yes on the ticket first):
   - a. `!` negation in `AnalysisIgnorePattern` + `AnalysisIgnoreMatcher`, following Git: a folder inside an excluded folder can't
     be re-included. Literal-path roots must not be registered when a later `!` line overlaps them. About 150–300 lines plus tests.
   - b. `[...]` classes and `\` escapes. Small: the lexer, `unsupportedReason`, and segment matching.
   - c. Defaults for AI tool folders (`.claude`, `.omc`) and `coverage`. A one-line change to `AnalysisIgnoreDefaults`, but a
     product decision.
4. **Settings / flags:** reuse `ide.analysisignore.file.enabled`. No new registry key for a delta.
5. **Tests:** extend `AnalysisIgnorePatternTest` with Git-compatibility cases (negation order, re-include under an excluded
   parent, escapes) and `AnalysisIgnoreReindexTest` for indexing after an edit. Model the tests on `NonIncrementalContributorsUrlTest`
   and the registrar tests in `platform-tests/testSrc/com/intellij/workspaceModel/core/fileIndex/`.

Size: a from-scratch implementation like the one in section 0 is about 2,000 lines plus tests, so it is not something to send
unannounced. Delta (a) or (b) is a small PR of a few hundred lines.

## 3. Consequences for the plugin (until `.analysisignore` ships enabled)

- On 2025.3 (since-build 253) the plugin could drop the `.iml` writes. This route is untested on build 253. It would replace `ModuleRootModificationUtil.updateModel` /
  `addExcludeFolder` with a `DirectoryIndexExcludePolicy.getExcludeUrlsForProject()` returning the matched folder URLs. After each
  apply it would call `ProjectRootManagerEx.getInstanceEx(project).makeRootsChange(EmptyRunnable.INSTANCE,
  RootsChangeRescanningInfo.TOTAL_RESCAN)`. The non-incremental cost is acceptable for a small list. Excluded folders would then
  also cover folders outside modules.
- A third-party workspace entity + `WorkspaceFileIndexContributor` is possible. It needs entity code generation, and the
  `directoryOnly` / unscoped exclusion methods are internal. Not worth it for a plugin.
- Once `.analysisignore` is on by default, the plugin should detect it and offer to convert `.indexignore` → `.analysisignore`.
  Lines with `!`, `[...]` or escapes would be flagged, since `.analysisignore` doesn't support them.

## 4. Risks

- **Duplicate work:** the feature is in active development. A competing PR would be rejected and would waste reviewers' time.
- **Semantics:** wrongly excluding generated sources breaks highlighting and compilation. JetBrains gave this reason
  (IJPL-72975 comment, 2024-08-10) for not auto-excluding everything that is gitignored.
- **Performance:** the patterns run in the file index and VFS hot paths. Recent commits (IJPL-261299, IJPL-259359) tune exactly
  this, so a delta needs benchmarks or a reviewer's OK.
- **APIs:** the registrar methods `.analysisignore` relies on are `@ApiStatus.Internal` and may change.

## 5. Process

`CONTRIBUTING.md` (intellij-community root, same commit) says:

> **Features (by prior agreement only).** If you want to add a feature, please discuss it with us first. We accept features only
> when they align with our roadmap for the relevant subsystem.

It also asks for an existing YouTrack ticket and for commit messages in the form `IJPL-252267 <subsystem>: <subject>`.
IJPL-252267 has no tags, so it is not `patch_welcome`. So the order is: post Draft 1 from `youtrack.md` on IJPL-252267, wait for the assignee
to agree on a specific change, then open a focused PR.
