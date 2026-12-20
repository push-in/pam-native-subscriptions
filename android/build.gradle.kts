plugins {
    id("com.android.library") version "9.2.0"
}

android {
    namespace = "dev.pam.subscriptions"
    compileSdk = 36

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        abortOnError = true
        warningsAsErrors = true
        disable += setOf("AndroidGradlePluginVersion", "GradleDependency", "NewerVersionAvailable")
    }
}

// The same dependencies as pam-native.plugin.json, which applications get.
dependencies {
    api(project(":plugin-api"))
    implementation("com.android.billingclient:billing:9.1.0")
    // ComponentActivity comes from the PAM Native host (androidx.fragment).
    compileOnly("androidx.activity:activity:1.8.1")
    testImplementation("junit:junit:4.13.2")
    // android.jar only has stubs of org.json; the JVM tests need the real one.
    testImplementation("org.json:json:20250517")
}

// Keep framework sources read-only: plugin-api outputs live in this harness.
subprojects {
    layout.buildDirectory.set(rootProject.layout.buildDirectory.dir("subprojects/$name"))
}
