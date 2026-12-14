import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Release signing key lives outside the repo: ~/.android/caldo-release.properties
val signingProps = Properties().apply {
    val f = File(System.getProperty("user.home"), ".android/caldo-release.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

// Personal defaults stay outside the repo. Build without them with -Pcaldo.private=none,
// or point elsewhere with -Pcaldo.private=/path/to/dir.
val privateSetting = providers.gradleProperty("caldo.private").orNull
val privateDir = when (privateSetting) {
    null -> File(System.getProperty("user.home"), ".config/caldo")
    "none" -> File("/nonexistent/caldo")
    else -> File(privateSetting)
}
val home = privateDir.resolve("home.json").takeIf { it.isFile }?.let {
    groovy.json.JsonSlurper().parse(it) as Map<*,*>
} ?: emptyMap<String,String>()
val trusted = privateDir.resolve("trusted-signer").takeIf { it.isFile }?.readText()?.trim().orEmpty()
val relay = home["listen"]?.toString().orEmpty()
val initial = home["heater"]?.toString().orEmpty()
val rate = home["rate"]?.toString()?.toFloatOrNull()?.takeIf { it in 0f..10f } ?: 0.30f
require(listOf(relay,initial).all { s -> s.all { it.isDigit() || it == '.' } })
require(trusted.isEmpty() || trusted.matches(Regex("[a-fA-F0-9]{64}")))
val networkRes = layout.buildDirectory.dir("generated/relay-res")
val makeNetworkConfig by tasks.registering {
    inputs.property("relay",relay)
    outputs.dir(networkRes)
    doLast {
        val file = networkRes.get().file("xml/relay_security.xml").asFile
        file.parentFile.mkdirs()
        val host = relay.ifBlank { "disabled.invalid" }
        file.writeText("""<network-security-config>
            <base-config cleartextTrafficPermitted="false"/>
            <domain-config cleartextTrafficPermitted="true"><domain includeSubdomains="false">$host</domain></domain-config>
        </network-security-config>""")
    }
}
tasks.named("preBuild").configure { dependsOn(makeNetworkConfig) }

android {
    sourceSets["main"].res.srcDir(networkRes)
    namespace = "it.caldo"
    compileSdk = 36

    defaultConfig {
        applicationId = "it.caldo"
        minSdk = 29
        targetSdk = 36
        versionCode = 4
        versionName = "1.2"
        buildConfigField("String","TRUSTED_SIGNER","\"$trusted\"")
        buildConfigField("String","RELAY","\"$relay\"")
        buildConfigField("String","INITIAL_IP","\"$initial\"")
        buildConfigField("float","RATE","${rate}f")
    }

    signingConfigs {
        if (signingProps.getProperty("storeFile") != null) {
            create("release") {
                storeFile = File(signingProps.getProperty("storeFile"))
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures { compose = true; buildConfig = true }



    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
}
