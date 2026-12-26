import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor

buildscript {
    repositories { mavenCentral() }
    dependencies { classpath("org.yaml:snakeyaml:2.7") }
}

plugins {
    id("com.android.application")
}

data class Edition(val phone: Boolean, val display: Boolean, val owner: Boolean) {
    // Each overlay supplies its own Android manifest, branding and resources.
    val overlay = when {
        owner -> "managed"
        display -> "kiosk"
        else -> "personal"
    }
}

fun readEditions(products: Set<String>): Map<String, Edition> {
    val text = providers.fileContents(layout.projectDirectory.file("editions.yaml")).asText.get()
    val options = LoaderOptions().apply { isAllowDuplicateKeys = false }
    val groups = Yaml(SafeConstructor(options)).load<Map<String, Map<String, Map<String, Any>>>>(text)
    // These implementations share a manifest or Kotlin source set. Reject misspelled
    // or missing switches instead of silently compiling a different set of features.
    val implementations = mapOf(
        "phone" to setOf("app_lock", "phone_sensors", "personal_location", "health_connect", "android_auto"),
        "display" to setOf("kiosk", "home_app", "motion_wake", "wallpaper"),
        "owner" to setOf("device_owner", "provisioning", "app_management", "managed_updates", "restart_recovery"),
    )
    require(groups.keys == implementations.keys) { "editions.yaml must define ${implementations.keys}" }
    for ((group, rows) in groups) {
        require(rows.keys == implementations.getValue(group)) {
            "editions.yaml: $group must define ${implementations.getValue(group)}"
        }
        for ((name, flags) in rows) {
            require(flags.keys == products && flags.values.all { it is Boolean }) {
                "editions.yaml: $name must specify a boolean for each of $products"
            }
        }
    }
    return products.associateWith { product ->
        fun enabled(group: String): Boolean {
            val switches = groups.getValue(group).values.map { it.getValue(product) }.distinct()
            require(switches.size == 1) { "editions.yaml: $product must select $group features together" }
            return switches.single() as Boolean
        }
        val edition = Edition(enabled("phone"), enabled("display"), enabled("owner"))
        require(edition.phone xor edition.display) { "$product must select either phone or display" }
        require(!edition.owner || edition.display) { "Device Owner requires display support in $product" }
        require(!edition.owner || product == "managed") { "Device Owner cannot ship in a Play product" }
        edition
    }
}

// Keep the same Product API for setup, saved installations and permission checks.
// The build chooses these values. Home Assistant, intents and screen size cannot change them.
abstract class GenerateProduct : DefaultTask() {
    @get:Input abstract val managed: ListProperty<String>
    @get:Input abstract val standaloneKiosk: ListProperty<String>
    @get:OutputDirectory abstract val output: DirectoryProperty

    @TaskAction
    fun generate() {
        fun matches(products: ListProperty<String>) = products.get().joinToString(" || ") {
            "BuildConfig.FLAVOR == \"$it\""
        }.ifEmpty { "false" }

        val file = output.file("com/smartqasa/view/Product.kt").get().asFile
        file.parentFile.mkdirs()
        file.writeText("""
            package com.smartqasa.view

            // Generated from app/editions.yaml.
            internal object Product {
                val managed = ${matches(managed)}
                val kiosk = managed || ${matches(standaloneKiosk)}
            }
        """.trimIndent() + "\n")
    }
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
            versionCode = 52
            versionName = "0.1.3-beta.2"
        }
        create("personal") {
            dimension = "product"
            versionCode = 41
            versionName = "0.1.0-internal.23"
        }
        create("kiosk") {
            dimension = "product"
            applicationId = "com.smartqasa.view.kiosk"
            versionCode = 19
            versionName = "0.1.0-internal.19"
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

val editions = readEditions(android.productFlavors.names)
for ((product, edition) in editions) {
    android.sourceSets.getByName(product) {
        setRoot("src/${edition.overlay}")
        if (!edition.owner) kotlin.srcDir("src/store/kotlin")
        if (edition.display) kotlin.srcDir("src/display/kotlin")
    }
}

androidComponents.onVariants { variant ->
    val owners = editions.filterValues { it.owner }.keys
    val kiosks = editions.filterValues { it.display && !it.owner }.keys
    val taskName = "generate${variant.name.replaceFirstChar { it.uppercase() }}Product"
    val product = tasks.register<GenerateProduct>(taskName) {
        managed.set(owners)
        standaloneKiosk.set(kiosks)
    }
    checkNotNull(variant.sources.kotlin).addGeneratedSourceDirectory(product, GenerateProduct::output)
}

dependencies {
    implementation(project(":core"))
    implementation("androidx.activity:activity-ktx:1.12.4")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.constraintlayout:constraintlayout:2.2.1")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.core:core-splashscreen:1.2.0")
    implementation("androidx.webkit:webkit:1.18.0")
    for ((product, edition) in editions) {
        if (edition.phone) {
            add("${product}Implementation", "androidx.health.connect:connect-client:1.1.0")
            add("${product}Implementation", "com.google.android.gms:play-services-location:21.3.0")
            add("${product}Implementation", "androidx.car.app:app:1.8.0")
            add("${product}Implementation", "androidx.car.app:app-projected:1.8.0")
        }
        if (edition.display) {
            add("${product}Implementation", "androidx.camera:camera-camera2:1.6.2")
            add("${product}Implementation", "androidx.camera:camera-lifecycle:1.6.2")
        }
    }
    implementation("com.google.android.material:material:1.13.0")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")

    testImplementation("org.jetbrains.kotlin:kotlin-test-junit:2.3.21")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("com.squareup.okhttp3:mockwebserver3:5.5.1")
    androidTestImplementation("com.squareup.okhttp3:mockwebserver3:5.5.1")
    androidTestImplementation("androidx.test:runner:1.7.0")
}
