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

configurations.configureEach {
    if (name.endsWith("UnitTestCompileClasspath") || name.endsWith("UnitTestRuntimeClasspath")) {
        resolutionStrategy.dependencySubstitution {
            substitute(module("io.github.dokar3:quickjs-kt-android"))
                .using(module("io.github.dokar3:quickjs-kt-jvm:1.1.3"))
                .because("Run JVM unit tests against the real QuickJS native library for the host OS")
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

    implementation("io.github.dokar3:quickjs-kt-android:1.1.3")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
}
