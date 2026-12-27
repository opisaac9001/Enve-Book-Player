pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "0.10.0"
}
dependencyResolutionManagement {
    @Suppress("UnstableApiUsage")
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        exclusiveContent {
            forRepository {
                ivy("https://github.com/k2-fsa/sherpa-onnx/releases/download") {
                    name = "sherpa-onnx releases"
                    patternLayout { artifact("v[revision]/[module]-[revision].[ext]") }
                    metadataSources { artifact() }
                }
            }
            filter { includeModule("com.k2fsa.sherpa.onnx", "sherpa-onnx-static-link-onnxruntime") }
        }
    }
}

rootProject.name = "Enve"
include(":app")
include(":core")
include(":engine-api")
include(":settings-pairing")
include(":engine")
include(":hearth-ui")
include(":audiobookshelf")
include(":storyteller")
include(":komga")
include(":local")
include(":plex")
include(":bookorbit")
include(":envelibrary")
include(":silo")
include(":wear-protocol")
include(":wear")

if (providers.gradleProperty("enveWoofSource").isPresent) {
    include(":woof-runtime")
    project(":woof-runtime").projectDir = file("BuildSupport/WoofRuntime")
}

val phoneTasks = gradle.startParameter.taskNames.map { it.removePrefix(":").removePrefix("app:") }
val playDelivery = providers.gradleProperty("enve.playDelivery").orNull?.toBooleanStrict()
    ?: phoneTasks.any { it in setOf("bundle", "bundleDebug", "bundleRelease") }
if (playDelivery) {
    require(phoneTasks.none { it in setOf("assemble", "assembleDebug", "assembleRelease") }) {
        "Build the standalone APK and Play bundle in separate Gradle invocations."
    }
    include(":delivery:translation", ":delivery:recognition")
    for (language in listOf("en", "de", "es", "fi", "fr", "sv")) {
        include(":delivery:words_$language")
    }
    project(":delivery").children.forEach { it.buildFileName = "../pack.gradle.kts" }
}
