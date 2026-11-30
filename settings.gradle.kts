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
rootProject.name = "MesProjets"
include(":app")

// Chaque dossier de projets/ qui contient un build.gradle.kts est un module : rien à déclarer à la main.
file("projets").listFiles()
    ?.filter { File(it, "build.gradle.kts").exists() }
    ?.sortedBy { it.name }
    ?.forEach { dossier ->
        include(":${dossier.name}")
        project(":${dossier.name}").projectDir = dossier
    }
