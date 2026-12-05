plugins { id("betterzslf.kmp-library") }

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":feature:content:domain"))
            implementation(project(":core:network-session"))
            implementation(project(":core:service-hours"))
            implementation(libs.ktor.core)
            implementation(libs.coroutines.core)
            implementation(libs.ksoup)
        }
        commonTest.dependencies {
            implementation(project(":core:storage"))
            implementation(libs.ktor.mock)
            implementation(libs.coroutines.test)
        }
    }
}
