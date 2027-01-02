plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "ru.mailchat.app"
    compileSdk = 35
    defaultConfig {
        applicationId = "ru.mailchat.app"
        manifestPlaceholders["appAuthRedirectScheme"] = "com.googleusercontent.apps.150613527215-b8pfo2q526mpvgihvlj03iq9kmjpdn9i"
        minSdk = 26
        targetSdk = 35
        versionCode = 223
        versionName = "1.2.223"
        val oauthClientId = providers.gradleProperty("googleOAuthClientId").orElse(providers.environmentVariable("GOOGLE_OAUTH_CLIENT_ID")).getOrElse("REPLACE_WITH_GOOGLE_OAUTH_CLIENT_ID")
        buildConfigField("String", "GOOGLE_OAUTH_CLIENT_ID", "\"$oauthClientId\"")
        val diagnosticsToken = providers.environmentVariable("DIAGNOSTICS_GITHUB_TOKEN").getOrElse("")
        buildConfigField("String", "DIAGNOSTICS_GITHUB_TOKEN", "\"$diagnosticsToken\"")
    }
    signingConfigs {
        create("mcPersistent") {
            val keystorePath = System.getenv("MC_KEYSTORE_PATH")
            if (!keystorePath.isNullOrBlank()) {
                storeFile = file(keystorePath)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        getByName("debug") {
            if (!System.getenv("MC_KEYSTORE_PATH").isNullOrBlank()) {
                signingConfig = signingConfigs.getByName("mcPersistent")
            }
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("net.openid:appauth:0.11.1")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("com.android.tools.build:apksig:8.7.3")
    implementation("org.bouncycastle:bcprov-jdk18on:1.80")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.work:work-testing:2.10.0")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
}


// Keep the complete failure message from the two-phone acoustic simulation in
// GitHub Actions logs (including failed stage, per-phone states and diagnostics).
tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    // Robolectric defaults to repo1.maven.org, which is frequently rate-limited in CI.
    // Use Maven Central's canonical endpoint for its Android SDK artifacts.
    systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
    if (providers.gradleProperty("mc.skipAcousticSimulation").orNull == "true") {
        filter {
            excludeTestsMatching("ru.mailchat.ut.adapters.audio.AcousticTwoPhoneSimulationTest")
        }
    }
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
