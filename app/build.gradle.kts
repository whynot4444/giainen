import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// App "Giải nén" (WEIRDSTORE): mở .zip / .rar (cả RAR5, nhiều phần) / .7z, giải nén cạnh file rồi xóa sạch file nén.
// Nơi để thông tin ký nằm trong local.properties của máy build (không đưa lên git).
val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.isFile }?.reader(Charsets.UTF_8)?.use { load(it) }
}
val keyFile = localProps.getProperty("giainen.khoa")?.trim()?.takeIf { it.isNotEmpty() }?.let { File(it) }
val keyProps: Properties? = if (keyFile?.isFile == true) Properties().apply { keyFile.reader(Charsets.UTF_8).use { load(it) } } else null

android {
    namespace = "com.weirdstore.giainen"
    compileSdk {
        version = release(37)
    }
    defaultConfig {
        applicationId = "com.weirdstore.giainen"
        minSdk = 29
        targetSdk = 37
        versionCode = 1
        versionName = "1.0.0"
        // Máy trong nhà đều ARM 64-bit
        ndk { abiFilters += listOf("arm64-v8a") }
    }
    signingConfigs {
        if (keyProps != null) create("weirdstore") {
            val sf = File(keyProps.getProperty("storeFile").trim())
            storeFile = listOf(sf, File(sf.path.removeSuffix(".jks")), File(sf.path + ".jks")).firstOrNull { it.isFile } ?: sf
            storePassword = keyProps.getProperty("storePassword").trim()
            keyAlias = keyProps.getProperty("keyAlias").trim()
            keyPassword = (keyProps.getProperty("keyPassword") ?: keyProps.getProperty("storePassword")).trim()
            enableV1Signing = false
            enableV2Signing = true
            enableV3Signing = true
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (keyProps != null) signingConfig = signingConfigs.getByName("weirdstore")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    // Bộ máy 7-Zip (LGPL 2.1, chỉ dùng thư viện, không chép code): zip, rar, rar5, 7z, nhiều phần, có mật khẩu
    implementation("com.sorrowblue.sevenzipjbinding:7-Zip-JBinding-4Android:16.02-2.03.1")
}

// Build -> Assemble Project là có luôn bản release; chép ra tên dễ nhận: GiaiNen-<phiên bản>.apk
tasks.matching { it.name == "assembleDebug" }.configureEach { finalizedBy("assembleRelease") }
tasks.matching { it.name == "assembleRelease" }.configureEach {
    val outDir = layout.buildDirectory.dir("outputs/apk/release")
    val ver = android.defaultConfig.versionName ?: "0"
    val hasKey = keyProps != null
    val keyPath = keyFile.path
    doLast {
        val dir = outDir.get().asFile
        val signed = File(dir, "app-release.apk")
        if (hasKey && signed.isFile) {
            val out = File(dir, "GiaiNen-$ver.apk")
            signed.copyTo(out, overwrite = true)
            println("ĐÃ KÝ: $out")
        } else {
            println("CHƯA KÝ: chưa có $keyPath – xem hướng dẫn đầu file app/build.gradle.kts")
        }
    }
}
