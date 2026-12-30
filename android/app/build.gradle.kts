import java.net.URI
import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val onnxRuntime = "1.23.2"

/**
 * Baixa os modelos do openWakeWord durante o build. Eles usam a licença CC BY-NC-SA 4.0
 * (uso não comercial), por isso ficam fora do repositório.
 */
abstract class DownloadWakeModels : DefaultTask() {
    @get:Input
    abstract val baseUrl: Property<String>

    @get:Input
    abstract val sha256: MapProperty<String, String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun run() {
        sha256.get().forEach { (name, expected) ->
            val bytes = URI("${baseUrl.get()}/$name").toURL().openStream().use { it.readBytes() }
            val actual = MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it) }
            check(actual == expected) { "Modelo $name com SHA-256 inesperado: $actual" }
            outputDir.get().file(name).asFile.writeBytes(bytes)
        }
    }
}

val wakeModels = tasks.register<DownloadWakeModels>("downloadWakeModels") {
    baseUrl.set("https://github.com/dscripka/openWakeWord/releases/download/v0.5.1")
    sha256.set(
        mapOf(
            "melspectrogram.onnx" to "ba2b0e0f8b7b875369a2c89cb13360ff53bac436f2895cced9f479fa65eb176f",
            "embedding_model.onnx" to "70d164290c1d095d1d4ee149bc5e00543250a7316b59f31d056cff7bd3075c1f",
            "hey_jarvis_v0.1.onnx" to "94a13cfe60075b132f6a472e7e462e8123ee70861bc3fb58434a73712ee0d2cb",
        ),
    )
    outputDir.set(layout.buildDirectory.dir("wakeModels"))
}

android {
    namespace = "app.assistente"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.assistente"
        minSdk = 31
        targetSdk = 36
        versionCode = 34
        versionName = "0.22.0"
        ndk { abiFilters += "arm64-v8a" }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

androidComponents {
    onVariants { it.sources.assets?.addGeneratedSourceDirectory(wakeModels, DownloadWakeModels::outputDir) }
}

dependencies {
    implementation("com.microsoft.onnxruntime:onnxruntime-android:$onnxRuntime")
    implementation("org.itadaki:bzip2:0.9.1")
    implementation("net.java.dev.jna:jna:5.17.0@aar")
    testImplementation("com.microsoft.onnxruntime:onnxruntime:$onnxRuntime")
    testImplementation("net.java.dev.jna:jna:5.17.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

tasks.withType<Test>().configureEach {
    dependsOn(wakeModels)
    systemProperty("wakeModels", layout.buildDirectory.dir("wakeModels").get().asFile.path)
}
