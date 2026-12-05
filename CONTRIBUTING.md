# Contributing

Thanks for helping! Issues and pull requests are welcome.

## Build and run

No Gradle: `build.sh` compiles with `javac` against an installed IntelliJ IDEA (2025.3 or newer) and needs JDK 21+
(the IDE's bundled runtime is used when none is found).

```bash
./build.sh           # compile, run the matcher tests, write dist/index-ignore-<version>.jar
./build.sh install   # also copy the jar into the IDE plugins folder; restart the IDE
IDE=/path/to/idea ./build.sh   # build against another IDE install
```

## Layout

| Path | What |
|---|---|
| `src/seunggabi/indexignore/IgnoreRules.java` | `.gitignore`-syntax matcher, no IntelliJ classes |
| `src/seunggabi/indexignore/IndexIgnore.java` | project service: scan, diff, apply excluded folders, listeners |
| `src/seunggabi/indexignore/Editor.java` | highlighting and completion for `.indexignore` |
| `test/` | plain-Java matcher tests, run by every build |
| `resources/META-INF/plugin.xml` | plugin descriptor, version and change notes |

## Pull requests

- Keep to public IntelliJ Platform APIs (since-build 253); CI builds against IntelliJ 2025.3.
- Add matcher test cases for syntax changes.
- A release happens when the `<version>` in `plugin.xml` changes on `main`; add a change-notes line for it.
- PRs are merged with merge commits.

By contributing you agree that your work is licensed under the [MIT License](LICENSE) and you follow the
[Code of Conduct](CODE_OF_CONDUCT.md).
