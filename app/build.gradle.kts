import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

// 更新日志：应用内「更新日志」页读 assets/changelog.md。
// 内容直接取仓库根目录的 CHANGELOG.md，构建时复制过去，避免两份内容各改各的。
val syncChangelog by tasks.registering(Copy::class) {
    from(rootProject.file("CHANGELOG.md"))
    into(layout.projectDirectory.dir("src/main/assets"))
    rename { "changelog.md" }
}

android {
    namespace = "io.github.sol01st.nobrowser"
    compileSdk = 37
    compileSdkMinor = 2
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "io.github.sol01st.nobrowser"
        minSdk = 33
        targetSdk = 34
        versionCode = 45
        versionName = "5.1.3"
    }

    // AGP 9 起 defaultConfig.resourceConfigurations 被移除，改用 androidResources.localeFilters
    androidResources {
        localeFilters += listOf("zh", "en")
    }

    // 签名信息一律从 gradle 属性读取，仓库里不保存任何密码：
    //   RELEASE_STORE_FILE / RELEASE_STORE_PASSWORD / RELEASE_KEY_ALIAS / RELEASE_KEY_PASSWORD
    // 写在 ~/.gradle/gradle.properties 或用 -P 传入。读不到就回退 debug 签名，clone 下来即可编译。
    signingConfigs {
        create("release") {
            val storePath = (project.findProperty("RELEASE_STORE_FILE") as String?)
                ?: "../keystore/release.jks"
            val ks = file(storePath)
            if (ks.exists()) {
                storeFile = ks
                storePassword = (project.findProperty("RELEASE_STORE_PASSWORD") as String?) ?: ""
                keyAlias = (project.findProperty("RELEASE_KEY_ALIAS") as String?) ?: ""
                keyPassword = (project.findProperty("RELEASE_KEY_PASSWORD") as String?) ?: ""
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = if (signingConfigs.getByName("release").storeFile != null) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
        debug {
            signingConfig = if (signingConfigs.getByName("release").storeFile != null) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources {
            merges += "META-INF/xposed/*"
            excludes += "META-INF/*.kotlin_module"
            excludes += "META-INF/version-control-info.textproto"
            excludes += "DebugProbesKt.bin"
        }
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

// 打包前先把更新日志同步进 assets
tasks.matching { it.name.startsWith("merge") && it.name.contains("Assets") }.configureEach {
    dependsOn(syncChangelog)
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(compose.runtime)
    implementation(compose.foundation)
    implementation(compose.ui)
    // 图标全部换成 miuix-icons-symbol（HyperOS Symbols 可变字重），Material 图标不再需要
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("androidx.core:core-ktx:1.16.0")
    // Miuix 0.9.5-rc06：整套统一版本。rc03 起图标体系换成 miuix-icons-symbol（可变字重符号），
    // 旧的 miuix-icons（静态矢量）停更在 rc02，依赖已被删掉的 MiuixIcons$Medium 等嵌套类。
    implementation("top.yukonga.miuix.kmp:miuix-ui:0.9.5-rc06")
    implementation("top.yukonga.miuix.kmp:miuix-icons-symbol:0.9.5-rc06")
    implementation("top.yukonga.miuix.kmp:miuix-preference:0.9.5-rc06")
    implementation("top.yukonga.miuix.kmp:miuix-glass:0.9.5-rc06")
    implementation("top.yukonga.miuix.kmp:miuix-blur:0.9.5-rc06")
    implementation("top.yukonga.miuix.kmp:miuix-material:0.9.5-rc06")
    // 真毛玻璃：提示条采样自己下层的内容再模糊（Android 12+ 走 RenderEffect，低版本自动回退成半透明底）
    implementation("dev.chrisbanes.haze:haze:1.6.10")

    // 小米焦点通知（超级岛）参数构造。纯 Bundle extras，不需要任何签名权限
    implementation("com.xzakota.hyper.notification:focus-api:1.4")

    compileOnly("io.github.libxposed:api:102.0.0")

    // LSPosed 的 service 通道：作用域读写 + 远程配置下发，全程不需要 root。
    // 自带 XposedProvider（authority 为 ${applicationId}.XposedService），由框架把 binder 送进来。
    implementation("io.github.libxposed:service:102.0.0")

    // 小窗：解开 android.app.ActivityOptions 的隐藏 API 限制（宿主进程内生效，不需要 root）
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:6.1")
}
