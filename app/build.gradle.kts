import java.net.URI


plugins {
    id("com.android.application") version "8.10.1"
    id("org.jetbrains.kotlin.android") version "2.1.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.21"
}

android {
    namespace = "org.opents.android"
    compileSdk = 36
    ndkVersion = "29.0.14206865"
    defaultConfig {
        applicationId = "org.opents.android"
        minSdk = 26
        targetSdk = 36
        ndk.abiFilters += listOf("arm64-v8a", "x86_64")
        versionCode = providers.gradleProperty("opents.versionCode").orElse("1").get().toInt()
            .also { require(it in 1..2_100_000_000) }
        versionName = providers.gradleProperty("opents.versionName").orElse("0.1.0").get()
            .also { require(Regex("[0-9A-Za-z][0-9A-Za-z.+-]*").matches(it)) }
        val updateFeed = providers.gradleProperty("opents.updateFeed").orElse("").get()
        if (updateFeed.isNotEmpty()) {
            val endpoint = URI(updateFeed)
            require(endpoint.scheme == "https" && endpoint.host != null && endpoint.userInfo == null &&
                endpoint.fragment == null && !updateFeed.contains('"') && !updateFeed.contains('\\'))
        }
        buildConfigField("String", "UPDATE_FEED", "\"$updateFeed\"")
        val updateChannel = providers.gradleProperty("opents.updateChannel").orElse("stable").get()
        require(updateChannel in setOf("stable", "prerelease", "snapshot"))
        buildConfigField("String", "UPDATE_CHANNEL", "\"$updateChannel\"")
    }
    buildFeatures { compose = true; buildConfig = true }
    sourceSets["main"].java.srcDir("build/generated/core/kotlin")
    sourceSets["main"].jniLibs.srcDir("build/generated/core/jniLibs")
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.05.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.0")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("net.java.dev.jna:jna:5.19.1@aar")
    implementation("org.rustls:rustls-platform-verifier:0.2.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
