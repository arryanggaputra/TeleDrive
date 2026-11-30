plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(17)
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    android {
        namespace = "com.drdisagree.teledrive.ui"
        compileSdk = 37
        minSdk = 26
        experimentalProperties["android.experimental.kmp.enableAndroidResources"] = true
    }

    jvm("desktop")

    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "TeleDriveUi"
            isStatic = true
            export(project(":shared"))
        }
    }

    sourceSets {
        val jvmCommonMain = create("jvmCommonMain") {
            dependsOn(commonMain.get())
            dependencies {
                implementation(libs.zxing.core)
            }
        }
        val iosMain = create("iosMain") {
            dependsOn(commonMain.get())
            dependencies {
                implementation(libs.qrcode.kotlin)
                implementation(libs.telephoto.zoomable)
            }
        }
        listOf(iosMain, getByName("iosArm64Main"), getByName("iosSimulatorArm64Main"))
            .forEach { it.languageSettings.optIn("kotlinx.cinterop.ExperimentalForeignApi") }
        named("iosArm64Main") { dependsOn(iosMain) }
        named("iosSimulatorArm64Main") { dependsOn(iosMain) }
        named("androidMain") {
            dependsOn(jvmCommonMain)
            dependencies {
                implementation(libs.androidx.core.ktx)
                implementation(libs.google.android.material)
            }
        }
        named("desktopMain") {
            dependsOn(jvmCommonMain)
        }
        named("desktopTest") {
            dependencies {
                implementation(compose.desktop.currentOs)
                implementation(libs.cmp.ui.test.junit4)
                implementation(libs.junit)
                implementation(libs.kotlinx.coroutines.test)
            }
        }
        commonMain {
            dependencies {
                api(project(":shared"))
                api(libs.cmp.runtime)
                api(libs.cmp.foundation)
                api(libs.cmp.ui)
                api(libs.cmp.ui.backhandler)
                api(libs.cmp.components.resources)
                api(libs.cmp.material3)
                api(libs.cmp.material.icons.extended)
                api(libs.jb.navigation.compose)
                api(libs.jb.material3.adaptive)
                api(libs.jb.lifecycle.viewmodel.compose)
                api(libs.jb.lifecycle.runtime.compose)
                implementation(project.dependencies.platform(libs.koin.bom))
                api(libs.koin.compose)
                api(libs.koin.compose.viewmodel)
                api(libs.androidx.paging.compose)
                api(libs.coil.compose)
                implementation(libs.kotlinx.serialization.json)
            }
        }
    }
}

val composeResourcesWithLegacyCodes = tasks.register<Sync>("composeResourcesWithLegacyCodes") {
    from("src/commonMain/composeResources")
    from("src/commonMain/composeResources/values-id") { into("values-in") }
    into(layout.buildDirectory.dir("generated/composeResourcesWithLegacyCodes"))
}

compose.resources {
    packageOfResClass = "com.drdisagree.teledrive.resources"
    publicResClass = true
    customDirectory(
        sourceSetName = "commonMain",
        directoryProvider = layout.dir(composeResourcesWithLegacyCodes.map { it.destinationDir })
    )
}
