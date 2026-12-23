plugins {
    id("com.android.application")
}

// The full Robolectric matrix loads several Android SDKs in one test worker.
tasks.withType<Test>().configureEach {
    maxHeapSize = "2g"
}

android {
    namespace = "com.smartqasa.view"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.smartqasa.view"
        minSdk = 26
        targetSdk = 37
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // The managed package retains its original component and signing lineage.
    // Play signs personal View independently. It cannot update a managed installation.
    flavorDimensions += "product"
    productFlavors {
        create("managed") {
            dimension = "product"
            versionCode = 38
            versionName = "0.1.0-beta.26"
        }
        create("personal") {
            dimension = "product"
            versionCode = 36
            versionName = "0.1.0-internal.18"
        }
        create("kiosk") {
            dimension = "product"
            applicationId = "com.smartqasa.view.kiosk"
            versionCode = 13
            versionName = "0.1.0-internal.13"
        }
    }
    sourceSets {
        for (variant in listOf("personal", "kiosk")) {
            getByName(variant).kotlin.srcDir("src/store/kotlin")
        }
        for (variant in listOf("managed", "kiosk")) {
            getByName(variant).kotlin.srcDir("src/display/kotlin")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
    testOptions.unitTests.isIncludeAndroidResources = true
}

dependencies {
    implementation(project(":core"))
    implementation("androidx.activity:activity-ktx:1.12.4")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.constraintlayout:constraintlayout:2.2.1")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.core:core-splashscreen:1.2.0")
    implementation("androidx.webkit:webkit:1.18.0")
    add("personalImplementation", "androidx.health.connect:connect-client:1.1.0")
    add("personalImplementation", "com.google.android.gms:play-services-location:21.3.0")
    add("personalImplementation", "androidx.car.app:app:1.8.0")
    add("personalImplementation", "androidx.car.app:app-projected:1.8.0")
    for (product in listOf("kiosk", "managed")) {
        add("${product}Implementation", "androidx.camera:camera-camera2:1.6.2")
        add("${product}Implementation", "androidx.camera:camera-lifecycle:1.6.2")
    }
    implementation("com.google.android.material:material:1.13.0")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")

    testImplementation("org.jetbrains.kotlin:kotlin-test-junit:2.3.21")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("com.squareup.okhttp3:mockwebserver3:5.5.1")
    androidTestImplementation("com.squareup.okhttp3:mockwebserver3:5.5.1")
    androidTestImplementation("androidx.test:runner:1.7.0")
}
