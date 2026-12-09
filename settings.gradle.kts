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
        // TikTok OpenSDK (Login Kit / Share Kit)
        maven("https://artifact.bytedance.com/repository/AwemeOpenSDK/")
    }
}

rootProject.name = "Clipflow"
include(":app")
