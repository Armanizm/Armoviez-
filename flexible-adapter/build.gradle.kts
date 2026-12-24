plugins {
    id("mihon.library")
}
android {
    namespace = "eu.davidea.flexibleadapter"
    lint { abortOnError = false }
}
dependencies {
    implementation(androidx.recyclerview)
}
