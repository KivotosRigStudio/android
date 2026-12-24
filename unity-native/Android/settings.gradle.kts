pluginManagement {
    repositories {
        google { content {
            includeGroupByRegex("com\\.android.*")
            includeGroupByRegex("com\\.google.*")
            includeGroupByRegex("androidx.*")
        } }
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        maven {
            url = uri("../builds/Android/UnityExport/host-maven")
            content { includeGroup("io.github.kivotos.player") }
        }
        google()
        mavenCentral()
    }
}
rootProject.name = "Studio"
