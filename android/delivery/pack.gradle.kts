plugins {
    id("com.android.dynamic-feature")
}

val pack = project.name
val libraries = when (pack) {
    "translation" -> listOf("translate:17.0.3", "language-id:17.0.6")
    "recognition" -> listOf("text-recognition:16.0.1", "text-recognition-bundled-common:17.0.0")
    else -> emptyList()
}
val archives = configurations.create("packArchives") {
    isCanBeConsumed = false
    isTransitive = false
}
dependencies {
    add("implementation", project(":app"))
    add("coreLibraryDesugaring", "com.android.tools:desugar_jdk_libs:2.1.5")
    for (library in libraries) add(archives.name, "com.google.mlkit:$library@aar")
}
val output = layout.buildDirectory.dir("generated/pack")
val collectPack = tasks.register<Sync>("collectPack") {
    into(output)
    if (pack.startsWith("words_")) {
        val code = pack.removePrefix("words_")
        from(rootProject.file("engine/src/main/assets/insights/ReadingFrequency-$code.bin")) {
            into("assets/insights")
        }
    } else {
        from(archives.elements.map { files -> files.map { zipTree(it.asFile) } }) {
            include("jni/**", "assets/**")
        }
    }
}
tasks.named("preBuild") { dependsOn(collectPack) }
android {
    namespace = "com.enve.packs.$pack"
    compileSdk = 36
    defaultConfig.minSdk = 26
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    sourceSets.getByName("main") {
        assets.srcDir(files(output.map { it.dir("assets") }).builtBy(collectPack))
        jniLibs.srcDir(files(output.map { it.dir("jni") }).builtBy(collectPack))
    }
}
