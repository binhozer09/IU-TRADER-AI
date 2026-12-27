plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}

android {
    namespace = "com.iutraderai"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.iutraderai"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        val cloudUrl = (project.findProperty("IU_TRADER_API_URL") as String?) ?: "https://iu-trader-ai-cloud-binhozer09-2720.vercel.app/v1/analyze"
        buildConfigField("String", "CLOUD_API_URL", "\"$cloudUrl\"")
    }

    buildFeatures { buildConfig = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}