pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // Fallback source for TDLib builds published on JitPack (only com.github.* is allowed from here)
        maven("https://jitpack.io") { content { includeGroup("com.github.paradox1905006") } }
    }
}
rootProject.name = "VaultX"
include(":app")
