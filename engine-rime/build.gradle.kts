plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
}

val enableNativeRime = project.findProperty("enableNativeRime")?.toString()?.toBoolean() == true

android {
    namespace = "io.silentink.ime.rime"
    compileSdk = 34

    defaultConfig {
        minSdk = 29
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
        if (enableNativeRime) {
            externalNativeBuild {
                cmake {
                    cppFlags += listOf("-std=c++17", "-fvisibility=hidden", "-O2")
                    arguments += listOf("-DANDROID_STL=c++_shared")
                }
            }
        }
    }

    if (enableNativeRime) {
        externalNativeBuild {
            cmake {
                path = file("src/main/cpp/CMakeLists.txt")
                version = "3.22.1"
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation(project(":core-privacy"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
}
