plugins {
    id("com.android.application")
}

android {
    namespace = "io.github.vladburda.chromecastshare"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.vladburda.chromecastshare"
        minSdk = 29 // the first version that lets an app capture the sound of others
        // From 37 on, reaching the TV box needs a permission that the user has to grant.
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        viewBinding = true
    }

    lint {
        warningsAsErrors = false
        abortOnError = true
    }
}

dependencies {
    implementation(project(":stream"))
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("androidx.lifecycle:lifecycle-service:2.11.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.1")
    implementation("androidx.mediarouter:mediarouter:1.9.1")
    implementation("com.google.android.gms:play-services-cast-framework:23.0.0")
    implementation("com.google.android.material:material:1.14.0")
    androidTestImplementation("androidx.test:rules:1.7.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
