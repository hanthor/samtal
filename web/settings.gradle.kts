// The web app's own build: ./gradlew -p web :app:wasmJsBrowserDistribution (web/README.md).
pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    // Kotlin adds the places it gets Node, Yarn and Binaryen from to the project itself.
    repositoriesMode.set(RepositoriesMode.PREFER_PROJECT)
    repositories { google(); mavenCentral() }
    versionCatalogs { create("libs") { from(files("../gradle/libs.versions.toml")) } }
}
rootProject.name = "SamtalWeb"
include(":app")
