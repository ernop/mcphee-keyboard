import com.android.build.gradle.internal.tasks.DeviceProviderInstrumentTestTask

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.serialization")
}

fun gitOutput(vararg args: String): String {
    val execResult = providers.exec {
        workingDir = rootProject.projectDir
        isIgnoreExitValue = true
        commandLine("git", *args)
    }
    val exitCode = execResult.result.get().exitValue
    check(exitCode == 0) {
        "git ${args.joinToString(" ")} failed ($exitCode): ${execResult.standardError.asText.get().trim()}"
    }
    return execResult.standardOutput.asText.get().trim()
}

val gitBuildNumber = gitOutput("rev-list", "--count", "HEAD").toInt().also { count ->
    check(count > 0) { "Expected positive git commit count for versionCode, got $count" }
}
val gitSha = gitOutput("rev-parse", "--short", "HEAD").also { sha ->
    check(sha.isNotBlank()) { "Expected non-empty git short SHA" }
}
val gitDirty = gitOutput("status", "--porcelain").isNotEmpty()
val gitRef = if (gitDirty) "$gitSha-dirty" else gitSha
val buildTimeEpochMs = System.currentTimeMillis()

android {
    namespace = "com.fuseki.mcpheekeyboard"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "com.fuseki.mcpheekeyboard"
        minSdk = 28
        targetSdk = 36
        versionCode = gitBuildNumber
        versionName = "0.2.0"

        buildConfigField("long", "BUILD_TIME_EPOCH_MS", "${buildTimeEpochMs}L")
        buildConfigField("String", "GIT_REF", "\"$gitRef\"")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        debug {
            isDebuggable = true
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.all {
            it.minHeapSize = "512m"
            it.maxHeapSize = "1536m"
            it.jvmArgs("-Xcheck:jni")
            it.testLogging {
                showStandardStreams = true
            }
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

// Android's test task can uninstall the app it tested, and the phone's recordings and learned words go with it.
// So it runs only when every device it would use says of itself that it is an emulator.
tasks.withType<DeviceProviderInstrumentTestTask>().configureEach {
    val adb = androidComponents.sdkComponents.adb
    doFirst {
        fun ask(vararg question: String): String = providers.exec {
            commandLine(adb.get().asFile.path, *question)
        }.standardOutput.asText.get().trim()

        // The devices the task is told to use, read the way it reads them itself; none named means all.
        val named = with(testRunnerFactory) {
            if (deviceSerialValues.isPresent) deviceSerialValues.get() else connectedCheckDeviceSerials.getOrElse(emptyList())
        }.ifEmpty { System.getenv("ANDROID_SERIAL").orEmpty().split(',').filter(String::isNotEmpty) }
        val devices = ask("devices").lines().map { it.split('\t') }.filter { it.size == 2 }
            .filter { (serial, _) -> named.isEmpty() || serial in named }
        val others = devices.filterNot { (serial, state) ->
            state == "device" && ask("-s", serial, "shell", "getprop", "ro.boot.qemu") == "1"
        }
        check(devices.isNotEmpty() && others.isEmpty()) {
            val found = if (devices.isEmpty()) "adb reports no device for it" else
                "Not known to be an emulator: " + others.joinToString { (serial, state) -> "$serial ($state)" }
            "$path does not run. $found. Android's test task can uninstall the keyboard when it is done, and the " +
                "recordings and learned words go with it, so here it runs on emulators only."
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.18.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")

    androidTestImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.6.2")
}
