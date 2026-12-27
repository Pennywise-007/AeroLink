pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "AeroLink"

include(
    ":app",
    ":app-ui",
    ":receiver-service",
    ":discovery-engine",
    ":airdrop-protocol",
    ":awdl-backend",
    ":transport-engine",
    ":file-manager",
    ":diagnostics",
)
