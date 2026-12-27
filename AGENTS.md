# qqq-android

Level: Installed by others

## Before editing

Read [README.md](README.md), [CONTRIBUTING.md](CONTRIBUTING.md) for setup and conventions on this branch.
Apply the existing project instructions in [CLAUDE-NOTES.md](CLAUDE-NOTES.md).
Edit the notes when project rules change. Keep `CLAUDE.md` as the single `@AGENTS.md` import.

## Where to work

Key files and directories include `qqq/`, `qqqsampleandroidmobileapp/`.
Separate local JVM checks from device tests. Record the emulator or hardware used.

## Checks

Check included modules in `settings.gradle.kts`. Use `./gradlew tasks` to identify checks for the affected module.
Run `git diff --check` and report failed or skipped checks, including any missing prerequisites.

## Differences

Use the checked-in Gradle wrapper and the plugin versions in `build.gradle.kts`. Keep signing and publishing separate from local checks.
