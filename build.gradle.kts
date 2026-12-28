plugins {
    id("com.android.application") version "9.1.1" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.10" apply false
    id("com.diffplug.spotless") version "8.1.0" apply false
}

tasks.register<Exec>("installGitHooks") {
    group = "verification"
    description = "Configures git core.hooksPath to use repository-tracked hooks in .githooks/."
    workingDir = rootDir
    commandLine("git", "config", "core.hooksPath", ".githooks")
    doLast {
        val preCommit = rootProject.file(".githooks/pre-commit")
        if (preCommit.exists()) {
            preCommit.setExecutable(true)
        }
        logger.lifecycle("Configured git core.hooksPath=.githooks")
    }
}
