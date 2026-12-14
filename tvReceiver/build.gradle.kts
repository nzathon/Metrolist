@file:Suppress("UnstableApiUsage")

import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.BuiltArtifactsLoader
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import java.io.File

abstract class ExportTvReceiverApkTask : DefaultTask() {
    @get:InputDirectory
    abstract val apkFolder: DirectoryProperty

    @get:Internal
    abstract val builtArtifactsLoader: Property<BuiltArtifactsLoader>

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun export() {
        val built =
            builtArtifactsLoader.get().load(apkFolder.get())
                ?: error("No TV Receiver APK was produced")
        val apkFile = File(built.elements.single().outputFile)
        val outDir = outputDirectory.get().asFile
        outDir.deleteRecursively()
        outDir.mkdirs()
        apkFile.copyTo(File(outDir, "metrolist-tv-receiver.apk"), overwrite = true)
    }
}

plugins {
    alias(libs.plugins.android.application)
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
        vendor.set(JvmVendorSpec.ADOPTIUM)
    }
}

android {
    namespace = "com.metrolist.tvreceiver"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "com.metrolist.tvreceiver"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = false
        }
    }

    lint {
        abortOnError = true
    }
}

val tvReceiverApkElements by configurations.creating {
    isCanBeConsumed = true
    isCanBeResolved = false
}

androidComponents {
    onVariants(selector().withBuildType("debug")) { variant ->
        val exportTask =
            tasks.register<ExportTvReceiverApkTask>("exportTvReceiverApk") {
                apkFolder.set(variant.artifacts.get(SingleArtifact.APK))
                builtArtifactsLoader.set(variant.artifacts.getBuiltArtifactsLoader())
                outputDirectory.set(layout.buildDirectory.dir("exported/tvReceiverApk"))
            }
        artifacts.add(tvReceiverApkElements.name, exportTask.flatMap { it.outputDirectory })
    }
}
