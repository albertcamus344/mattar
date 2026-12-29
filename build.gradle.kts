plugins {
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
    id("com.diffplug.spotless") version "8.12.0" apply false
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
