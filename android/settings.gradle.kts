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
        maven { url = uri("https://devrepo.kakaomobility.com/repository/kakao-mobility-android-knsdk-public/") }
        maven { url = uri("https://devrepo.kakaomobility.com/repository/kakao-mobility-android-locationsdk-release/") }
        maven { url = uri("https://jitpack.io") }
    }
}
rootProject.name = "nav-app-auto"
include(":app")
