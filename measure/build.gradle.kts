plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.java.flac.encoder)
    implementation(libs.coroutines.core)
    // Low-level BC only (never register as a JCA provider). Matches SendspinDroid:
    // Android’s X25519 KeyFactory / provider lookup is unreliable across API levels.
    implementation(libs.bouncycastle)
    compileOnly(libs.json)
    testImplementation(libs.json)
    testImplementation(libs.junit.jupiter)
}

tasks.test {
    useJUnitPlatform()
}
