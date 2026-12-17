import java.util.Properties

plugins {
    id("com.android.application") version "8.13.2"
    id("org.jetbrains.kotlin.android") version "2.2.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.21"
}

android {
    namespace = "app.couplespace.twogether"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.couplespace.twogether"
        minSdk = 26
        targetSdk = 35
        versionCode = providers.gradleProperty("coupleVersionCode").orElse("26").get().toInt()
        versionName = providers.gradleProperty("coupleVersionName").orElse("1.0.8").get()
        require(versionCode in 1..2_100_000_000 && !versionName.isNullOrBlank()) { "Invalid APK version" }
        val server = providers.gradleProperty("coupleServerUrl").orElse("http://127.0.0.1:8090").get()
        require(server.matches(Regex("https?://[A-Za-z0-9.:-]+"))) { "coupleServerUrl must be a server origin" }
        buildConfigField("String", "SERVER_URL", "\"$server\"")
        val fallback = providers.gradleProperty("enableDnsFallback").orElse("false").get().toBooleanStrict()
        buildConfigField("boolean", "ENABLE_DNS_FALLBACK", fallback.toString())
        val local = Properties()
        rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use(local::load)
        val key = providers.gradleProperty("AMAP_API_KEY").orElse(providers.environmentVariable("AMAP_API_KEY"))
            .orElse(local.getProperty("AMAP_API_KEY", "")).get().trim()
        manifestPlaceholders["AMAP_API_KEY"] = key
        buildConfigField("boolean", "AMAP_CONFIGURED", key.isNotBlank().toString())
    }

    buildTypes {
        debug {
            manifestPlaceholders["allowHttp"] = "true"
        }
        release {
            manifestPlaceholders["allowHttp"] = "false"
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "amap-rules.pro")
            val signingStore = providers.environmentVariable("COUPLE_KEYSTORE").orNull
            if (signingStore != null) {
                signingConfig = signingConfigs.create("production") {
                    storeFile = file(signingStore)
                    storePassword = providers.environmentVariable("COUPLE_STORE_PASSWORD").get()
                    keyAlias = providers.environmentVariable("COUPLE_KEY_ALIAS").get()
                    keyPassword = providers.environmentVariable("COUPLE_KEY_PASSWORD").get()
                }
            }
        }
    }

    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    implementation(platform("androidx.compose:compose-bom:2025.11.00"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    implementation("androidx.compose.material:material-icons-core")
    implementation("io.github.kyant0:backdrop:1.0.6")
    implementation("io.github.kyant0:shapes:1.2.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:okhttp-sse:4.12.0")
    implementation("com.squareup.okhttp3:okhttp-dnsoverhttps:4.12.0")
    // 9.8.3 truncates tagged heap pointers on ARM64 when the home map is disposed.
    implementation("com.amap.api:3dmap-location-search:11.3.100_loc11.3.101_sea9.8.1")
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-ui:1.8.0")
    implementation("androidx.media3:media3-transformer:1.8.0")
    implementation("androidx.exifinterface:exifinterface:1.4.1")
}
