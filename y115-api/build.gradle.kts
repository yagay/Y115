plugins {
    alias(libs.plugins.android.library)
}
android {
    namespace = "com.yagay.y115.api"
    compileSdk = 37
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    testOptions {
        unitTests { isReturnDefaultValues = true }
    }
}
dependencies {
    testImplementation(libs.junit)
}
