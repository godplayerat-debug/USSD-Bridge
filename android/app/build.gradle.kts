plugins { id("com.android.application"); kotlin("android") }
android {
    namespace = "ir.ussdbridge"; compileSdk = 34
    defaultConfig { applicationId = "ir.ussdbridge"; minSdk = 26; targetSdk = 34; versionCode = 4; versionName = "1.3" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    buildTypes { getByName("debug") { isMinifyEnabled = false } }
}
dependencies { }
