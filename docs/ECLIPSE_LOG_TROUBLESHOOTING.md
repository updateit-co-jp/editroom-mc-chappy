# Eclipse error-log cleanup

## Deleted local p2 repositories

`ProvisionException` followed by `NoSuchFileException` for a local update-site ZIP means Eclipse still has an Available Software Site entry for a ZIP that has already been deleted or moved.

1. Open **Preferences / Settings**.
2. Open **Install/Update > Available Software Sites**.
3. Remove or disable every missing `jar:file:` entry that points to an old `editroom-mc-chappy-*.zip` or `codex-for-eclipse-*.zip` (the former product name).
4. Add only the current update-site ZIP when another installation or update is required.
5. Restart Eclipse. Use `-clean` once if the stale entries continue to be queried.

The installed MC-Chappy bundles are not removed by deleting the obsolete repository registrations. These registrations are only source locations used by p2.

## Gradle 7.4.2 on Java 21

`Unsupported class file major version 65` means the Gradle/Groovy runtime is too old to parse Java 21 classes. This happens, for example, when Gradle 7.4.2 runs inside an Eclipse process that uses Java 21.

Choose one resolution:

- Upgrade the project's Gradle Wrapper to Gradle 8.5 or later, then refresh the Gradle project.
- Keep Gradle 7.4.2 and configure Buildship to run that Gradle build with JDK 17.

For the compatibility-first option on macOS, locate JDK 17 with:

```bash
/usr/libexec/java_home -v 17
```

Set that path as the Gradle JVM in Eclipse's Gradle preferences, stop existing Gradle daemons, and refresh the project.
