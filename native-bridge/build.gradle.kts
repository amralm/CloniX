plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "dev.cloneforge.nativebridge"
    compileSdk = 35

    defaultConfig {
        minSdk = 28
        externalNativeBuild {
            cmake {
                // Static STL + lsplant-standalone avoids libc++_shared.so ABI collisions with target APKs like Bing
                arguments += "-DANDROID_STL=c++_static"
            }
        }
        ndk {
            // ShadowHook supports thumb/arm32 and arm64 only
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    buildFeatures {
        prefab = true
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(libs.shadowhook)
    val localLsplantVer = System.getenv("LSPLANT_LOCAL_VER")?.takeIf { it.isNotBlank() }
    if (localLsplantVer != null) {
        implementation("org.lsposed.lsplant:lsplant-standalone:$localLsplantVer")
    } else {
        implementation(libs.lsplant)
    }
    implementation(libs.xdl)
}
