plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.stellariumclone"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.stellariumclone"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "1.1.0"

        // Repo the in-app updater checks for new Releases (override with
        // -PgithubOwner=... -PgithubRepo=... on the gradle command line).
        val ghOwner = (project.findProperty("githubOwner") as String?) ?: "YOUR_GITHUB_USERNAME"
        val ghRepo = (project.findProperty("githubRepo") as String?) ?: "stellarium-clone"
        buildConfigField("String", "GITHUB_OWNER", "\"$ghOwner\"")
        buildConfigField("String", "GITHUB_REPO", "\"$ghRepo\"")
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    // Only for FileProvider (installing downloaded update APKs).
    implementation("androidx.core:core:1.13.1")
}
