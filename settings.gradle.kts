pluginManagement {
    repositories { google(); maven("https://maven-central.storage-download.googleapis.com/maven2/") { name = "MavenCentralGcsMirror" }; mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    // Maven Central rate-limits CI runners (HTTP 429): try Google's mirror of it first, Central itself as fallback
    repositories { google(); maven("https://maven-central.storage-download.googleapis.com/maven2/") { name = "MavenCentralGcsMirror" }; mavenCentral() }
}
rootProject.name = "MagicBrowser"
include(":app")
