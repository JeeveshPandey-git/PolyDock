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

rootProject.name = "PolyDock"
include(":app", ":core:module", ":core:protocol", ":core:transport", ":feature:gamepad", ":feature:input", ":feature:sync")
