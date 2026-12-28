import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("kotlin-parcelize")
    id("com.google.devtools.ksp")
    id("com.google.dagger.hilt.android")
}

val foliateSource = rootProject.layout.projectDirectory.dir("ThirdParty/foliate-js")
val foliateMetadata = rootProject.layout.projectDirectory.dir("BuildSupport/FoliateRuntime")
val generatedFoliateAssets = layout.buildDirectory.dir("generated/foliateRuntime/assets")
val generatedLegalAssets = layout.buildDirectory.dir("generated/legal/assets")
val nightlyCode = providers.gradleProperty("enve.nightlyCode").orNull?.toInt()
val releaseKeystoreFile = providers.environmentVariable("ENVE_RELEASE_KEYSTORE_FILE").orNull
val releaseStorePassword = providers.environmentVariable("ENVE_RELEASE_STORE_PASSWORD").orNull
val releaseKeyAlias = providers.environmentVariable("ENVE_RELEASE_KEY_ALIAS").orNull
val releaseKeyPassword = providers.environmentVariable("ENVE_RELEASE_KEY_PASSWORD").orNull
val releaseSigningValues = listOf(
    releaseKeystoreFile,
    releaseStorePassword,
    releaseKeyAlias,
    releaseKeyPassword,
)
val releaseSigningConfigured = releaseSigningValues.all { !it.isNullOrBlank() }

check(releaseSigningValues.none { !it.isNullOrBlank() } || releaseSigningConfigured) {
    "Release signing requires ENVE_RELEASE_KEYSTORE_FILE, ENVE_RELEASE_STORE_PASSWORD, " +
        "ENVE_RELEASE_KEY_ALIAS, and ENVE_RELEASE_KEY_PASSWORD."
}
val foliateRuntimeFiles = listOf(
    "view.js",
    "epub.js",
    "mobi.js",
    "vendor/fflate.js",
    "epubcfi.js",
    "progress.js",
    "overlayer.js",
    "text-walker.js",
    "search.js",
    "tts.js",
    "footnotes.js",
    "vendor/zip.js",
)
val patchedFoliateRuntimeFiles = listOf(
    "fixed-layout.js",
    "paginator.js",
)

val generateFoliateRuntimeAssets = tasks.register<Sync>("generateFoliateRuntimeAssets") {
    into(generatedFoliateAssets)

    from(foliateSource) {
        include(*foliateRuntimeFiles.toTypedArray())
        into("foliate")
    }
    from(foliateSource) {
        include(*patchedFoliateRuntimeFiles.toTypedArray())
        into("foliate")
        filter { line: String ->
            when {
                line.contains("`allow-scripts` is needed") -> ""
                line.contains("bugs.webkit.org/show_bug.cgi?id=218086") -> ""
                else -> line.replace(
                    "allow-same-origin allow-scripts",
                    "allow-same-origin"
                )
            }
        }
    }
    from(foliateSource.file("LICENSE")) {
        into("licenses")
        rename { "foliate-LICENSE.txt" }
    }
    from(foliateMetadata) {
        include("UPSTREAM.txt", "zip.js-LICENSE.txt", "fflate-LICENSE.txt")
        into("licenses")
    }

    doFirst {
        check(foliateSource.file("view.js").asFile.isFile) {
            "Foliate submodule is missing. Run git submodule update --init --recursive."
        }
    }
    doLast {
        val expected = (
            foliateRuntimeFiles.map { "foliate/$it" }
                + patchedFoliateRuntimeFiles.map { "foliate/$it" }
                + listOf(
                    "licenses/foliate-LICENSE.txt",
                    "licenses/UPSTREAM.txt",
                    "licenses/zip.js-LICENSE.txt",
                    "licenses/fflate-LICENSE.txt",
                )
            ).toSet()
        val destination = generatedFoliateAssets.get().asFile
        val actual = destination.walkTopDown()
            .filter(File::isFile)
            .map { it.relativeTo(destination).invariantSeparatorsPath }
            .toSet()
        check(actual == expected) {
            "Generated Foliate runtime does not match its allowlist."
        }
        for (file in patchedFoliateRuntimeFiles) {
            check(!destination.resolve("foliate/$file").readText().contains("allow-scripts")) {
                "Publication scripts must remain disabled in $file."
            }
        }
    }
}

val generateLegalAssets = tasks.register<Sync>("generateLegalAssets") {
    into(generatedLegalAssets.map { it.dir("licenses") })

    from(rootProject.file("LICENSE.md")) { rename { "enve-LICENSE.txt" } }
    from(rootProject.file("NOTICE.md")) { rename { "enve-NOTICE.txt" } }
    from(rootProject.file("BuildSupport/Liseur/LICENSE.txt")) { rename { "liseur-MIT.txt" } }
    from(rootProject.file("settings-pairing/src/main/cpp/mbedtls/LICENSE")) { rename { "mbedtls-Apache-2.0.txt" } }
    from(rootProject.file("THIRD_PARTY_NOTICES.md")) { rename { "THIRD_PARTY_NOTICES.txt" } }
    from(rootProject.file("BuildSupport/Licenses/Apache-2.0.txt")) { rename { "ZXing-Apache-2.0.txt" } }
    from(rootProject.file("engine/src/main/cpp/libmobi/COPYING")) { rename { "libmobi-LGPL-3.0.txt" } }
    from(rootProject.file("engine/src/main/cpp/libmobi/PROVENANCE.md")) { rename { "libmobi-PROVENANCE.txt" } }
    from(rootProject.file("engine/src/main/cpp/whisper/LICENSE")) { rename { "whisper-MIT.txt" } }
    from(rootProject.file("engine/src/main/cpp/whisper/PROVENANCE.md")) { rename { "whisper-PROVENANCE.txt" } }
    from(rootProject.file("BuildSupport/Jcifs/LICENSE.txt")) { rename { "jcifs-ng-LGPL-2.1.txt" } }
    from(rootProject.file("BuildSupport/Jcifs/UPSTREAM.txt")) { rename { "jcifs-ng-UPSTREAM.txt" } }
    from(rootProject.file("BuildSupport/Licenses/Apache-2.0.txt")) { rename { "Qwen3-0.6B-LICENSE.txt" } }
    from(rootProject.file("BuildSupport/Licenses/Supertonic-3-OpenRAIL-M.txt"))
    from(rootProject.file("BuildSupport/Licenses/CC-BY-4.0.txt"))
    from(rootProject.file("BuildSupport/SherpaONNX/NOTICES.txt")) { rename { "sherpa-onnx-NOTICES.txt" } }
    from(rootProject.file("BuildSupport/Models/UPSTREAM.md")) { rename { "downloadable-models-UPSTREAM.txt" } }
    from(rootProject.file("BuildSupport/ProviderLogos/PROVENANCE.md")) { rename { "provider-logos-PROVENANCE.txt" } }
    from(rootProject.file("BuildSupport/ReaderFonts/UPSTREAM.md")) { rename { "reader-fonts-UPSTREAM.txt" } }
    from(rootProject.file("BuildSupport/ReaderFonts/Literata-OFL.txt")) { rename { "Literata-OFL-1.1.txt" } }
    from(rootProject.file("BuildSupport/ReaderFonts/Atkinson-Hyperlegible-Next-OFL.txt")) { rename { "Atkinson-Hyperlegible-Next-OFL-1.1.txt" } }
    from(rootProject.file("BuildSupport/ReaderFonts/Lexend-OFL.txt")) { rename { "Lexend-OFL-1.1.txt" } }
    from(rootProject.file("BuildSupport/Licenses/Apache-2.0.txt")) { rename { "pdf.js-Apache-2.0.txt" } }
    from(rootProject.file("ThirdParty/foliate-js/vendor/pdfjs/cmaps/LICENSE")) { rename { "pdf.js-CMaps-BSD.txt" } }
    from(rootProject.file("ThirdParty/foliate-js/vendor/pdfjs/standard_fonts/LICENSE_FOXIT")) { rename { "pdf.js-Foxit-fonts-BSD.txt" } }
    from(rootProject.file("ThirdParty/foliate-js/vendor/pdfjs/standard_fonts/LICENSE_LIBERATION")) { rename { "pdf.js-Liberation-fonts-OFL-1.1.txt" } }
    from(rootProject.file("ThirdParty/grimmory-branding/LICENSE")) { rename { "grimmory-MIT.txt" } }
    from(rootProject.file("ThirdParty/grimmory-branding/ASSET-LICENSE.md")) { rename { "grimmory-ASSET-LICENSE.txt" } }
    from(rootProject.file("ThirdParty/grimmory-branding/TRADEMARKS.md")) { rename { "grimmory-TRADEMARKS.txt" } }
}

android {
    namespace = "com.enve.app"
    val packs = rootProject.findProject(":delivery")?.subprojects.orEmpty()
    dynamicFeatures += packs.map { it.path }
    defaultConfig.buildConfigField("boolean", "PLAY_DELIVERY", packs.isNotEmpty().toString())
    if (packs.isNotEmpty()) {
        packaging.jniLibs.excludes += setOf(
            "**/libtranslate_jni.so", "**/liblanguage_id_l2c_jni.so", "**/libmlkit_google_ocr_pipeline.so",
        )
        androidResources.ignoreAssetsPatterns += listOf("mlkit-google-ocr-models", "tflite_langid.tflite.jpg")
    }
    compileSdk { version = release(36) { minorApiLevel = 1 } }
    buildToolsVersion = "35.0.0"
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = if (nightlyCode == null) "com.enve.app" else "com.enve.app.nightly"
        minSdk = 26
        targetSdk = 36
        val phoneReleaseNumber = providers.gradleProperty("enve.phoneReleaseNumber").get().toInt()
        require(phoneReleaseNumber in 1..999_999) { "Phone release number must stay below Wear version-code range" }
        versionCode = nightlyCode ?: phoneReleaseNumber
        versionName = if (nightlyCode == null) "1.2 build $phoneReleaseNumber" else "Nightly $nightlyCode"
        buildConfigField(
            "String",
            "SOURCE_PROVENANCE",
            "\"enve-android-source-cc91a725-7756-4324-a504-e063bcecbfe0\"",
        )

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    if (nightlyCode != null) {
        require(nightlyCode in 1..2_100_000_000)
        check(!releaseSigningConfigured) { "Nightly builds must not use the release keystore" }
        sourceSets.getByName("release").res.srcDir("src/nightly/res")
    }

    signingConfigs {
        if (releaseSigningConfigured) {
            create("release") {
                storeFile = file(requireNotNull(releaseKeystoreFile))
                storePassword = requireNotNull(releaseStorePassword)
                keyAlias = requireNotNull(releaseKeyAlias)
                keyPassword = requireNotNull(releaseKeyPassword)
            }
        }
    }

    buildTypes {
        release {
            if (releaseSigningConfigured) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isDebuggable = true
            applicationIdSuffix = ".debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    sourceSets.getByName("main").assets.srcDir(
        files(generatedFoliateAssets).builtBy(generateFoliateRuntimeAssets)
    )
    sourceSets.getByName("main").assets.srcDir(
        files(generatedLegalAssets).builtBy(generateLegalAssets)
    )

    packaging {
        resources {

            pickFirsts += "META-INF/nanohttpd/mimetypes.properties"
            pickFirsts += "META-INF/nanohttpd/default-mimetypes.properties"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {

    implementation(project(":core"))
    implementation(project(":engine-api"))
    implementation(project(":engine"))
    implementation(project(":hearth-ui"))
    implementation(project(":audiobookshelf"))
    implementation(project(":storyteller"))
    implementation(project(":komga"))
    implementation(project(":local"))
    implementation(project(":plex"))
    implementation(project(":bookorbit"))
    implementation(project(":envelibrary"))
    implementation(project(":silo"))
    implementation(project(":wear-protocol"))

    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")

    implementation("org.nanohttpd:nanohttpd:2.3.1")

    val composeBom = platform("androidx.compose:compose-bom:2025.08.00")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3:1.4.0")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.foundation:foundation")

    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-process:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("androidx.documentfile:documentfile:1.1.0")
    implementation("androidx.browser:browser:1.9.0")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("androidx.glance:glance-appwidget:1.1.1")

    implementation("androidx.navigation:navigation-compose:2.8.5")

    implementation("com.google.dagger:hilt-android:2.58")
    ksp("com.google.dagger:hilt-compiler:2.58")
    implementation("androidx.hilt:hilt-navigation-compose:1.2.0")

    implementation("androidx.work:work-runtime-ktx:2.12.0")
    implementation("androidx.hilt:hilt-work:1.2.0")
    ksp("androidx.hilt:hilt-compiler:1.2.0")

    implementation("androidx.paging:paging-runtime-ktx:3.3.5")
    implementation("androidx.paging:paging-compose:3.3.5")

    implementation("androidx.room:room-runtime:2.8.4")
    implementation("androidx.room:room-ktx:2.8.4")
    ksp("androidx.room:room-compiler:2.8.4")

    implementation("com.squareup.retrofit2:retrofit:2.11.0")
    implementation("com.squareup.retrofit2:converter-kotlinx-serialization:2.11.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:logging-interceptor:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.jsoup:jsoup:1.17.2")
    implementation("eu.agno3.jcifs:jcifs-ng:2.1.10")

    implementation("com.google.mlkit:genai-prompt:1.0.0-beta2")
    implementation("com.google.android.play:feature-delivery:2.1.0")
    implementation("com.google.mlkit:translate:17.0.3")
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.google.mlkit:language-id:17.0.6")
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.8.0")

    implementation("io.coil-kt:coil-compose:2.7.0")

    implementation("me.zhanghai.android.libarchive:library:1.1.6")

    implementation("androidx.media3:media3-exoplayer:1.10.0")
    implementation("androidx.media3:media3-session:1.10.0")
    implementation("androidx.media3:media3-ui:1.10.0")

    implementation("androidx.media3:media3-datasource-okhttp:1.10.0")

    implementation("androidx.media3:media3-cast:1.10.0")
    implementation("com.google.android.gms:play-services-cast-framework:21.5.0")
    implementation("com.google.android.gms:play-services-wearable:20.0.1")
    implementation("androidx.mediarouter:mediarouter:1.7.0")

    implementation("androidx.appcompat:appcompat:1.7.0")

    implementation("com.android.billingclient:billing:9.1.0")

    implementation("androidx.datastore:datastore-preferences:1.1.1")

    implementation("androidx.security:security-crypto:1.1.0-alpha06")

    implementation("org.readium.kotlin-toolkit:readium-shared:3.3.0")
    implementation("org.readium.kotlin-toolkit:readium-streamer:3.3.0")
    implementation("org.readium.kotlin-toolkit:readium-navigator:3.3.0")

    implementation("androidx.fragment:fragment-ktx:1.8.5")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    testImplementation("junit:junit:4.13.2")
    val mockWebServer = "com.squareup.okhttp3:mockwebserver:4.12.0"
    testImplementation(mockWebServer)
    androidTestImplementation(mockWebServer)
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
}

tasks.configureEach {
    if (
        name.startsWith("merge") && name.endsWith("Assets")
            || name.contains("lint", ignoreCase = true)
    ) {
        dependsOn(generateFoliateRuntimeAssets)
        dependsOn(generateLegalAssets)
    }
    if (name.startsWith("check") && name.endsWith("Classpath")) {
        enabled = false
    }
}

val releaseDependencyInventory = layout.buildDirectory.file("reports/release/dependencies.tsv")
val narratorRuntimeCoordinate = "com.k2fsa.sherpa.onnx:sherpa-onnx-static-link-onnxruntime:2.0.1"
val narratorRuntimeFiles = files(
    project(":engine").layout.buildDirectory.file("generated/sherpaOnnx/classes.jar"),
    project(":engine").layout.buildDirectory.file("generated/sherpaOnnx/jni/arm64-v8a/libsherpa-onnx-jni.so"),
).builtBy(":engine:extractSherpaOnnx")

tasks.register("generateReleaseDependencyInventory") {
    inputs.files(narratorRuntimeFiles)
    outputs.file(releaseDependencyInventory)
    doLast {
        val releaseRuntimeClasspath = configurations.getByName("releaseRuntimeClasspath")
        val artifacts = releaseRuntimeClasspath.incoming.artifactView {
            componentFilter { identifier ->
                identifier is org.gradle.api.artifacts.component.ModuleComponentIdentifier
            }
        }.artifacts.artifacts.map { "${it.id.componentIdentifier}" to it.file } +
            narratorRuntimeFiles.files.map { narratorRuntimeCoordinate to it }
        val lines = buildList {
            add("component\tartifact\tsha256")
            for ((component, artifact) in artifacts.sortedBy { "${it.first}:${it.second.name}" }) {
                val digest = MessageDigest.getInstance("SHA-256")
                artifact.inputStream().buffered().use { input ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        digest.update(buffer, 0, count)
                    }
                }
                val sha256 = digest.digest().joinToString("") { byte: Byte -> "%02x".format(byte) }
                add("$component\t${artifact.name}\t$sha256")
            }
        }
        releaseDependencyInventory.get().asFile.apply {
            parentFile.mkdirs()
            writeText(lines.joinToString("\n", postfix = "\n"))
        }
    }
}

tasks.register("verifyAcknowledgementsInventory") {
    inputs.file("src/main/res/raw/aboutlibraries.json")
    doLast {
        val releaseRuntimeClasspath = configurations.getByName("releaseRuntimeClasspath")
        val resolved = releaseRuntimeClasspath.incoming.resolutionResult.allComponents
            .mapNotNull { component ->
                val id = component.id as? org.gradle.api.artifacts.component.ModuleComponentIdentifier
                id?.let { "${it.group}:${it.module}" }
            }
            .toSet() + narratorRuntimeCoordinate.substringBeforeLast(':')
        val inventoryText = file("src/main/res/raw/aboutlibraries.json").readText()
        val missing = resolved.filterNot { coordinate ->
            listOf(coordinate, "$coordinate-android", "$coordinate-jvm")
                .any { candidate -> inventoryText.contains("\"uniqueId\":\"$candidate\"") }
        }.sorted()
        check(missing.isEmpty()) {
            "The in-app acknowledgements inventory is missing release dependencies:\n${missing.joinToString("\n")}"
        }
    }
}

tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    dependsOn("verifyAcknowledgementsInventory")
}
