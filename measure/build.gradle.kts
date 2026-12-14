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
    implementation(libs.okhttp)
    implementation(libs.json)
    testImplementation(libs.json)
    testImplementation(libs.junit.jupiter)
}

tasks.test {
    useJUnitPlatform()
}

tasks.register<JavaExec>("sendspinLab") {
    group = "verification"
    description = "Headless Sendspin pair + live-input stream against Music Assistant"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("audio.roomeq.sendspin.SendspinLabKt")
    workingDir = rootProject.projectDir
    // Example:
    //   ./gradlew :measure:sendspinLab -PmassArgs='https://mass.example 443 <player_id>'
    if (project.hasProperty("massArgs")) {
        args((project.property("massArgs") as String).split(" "))
    }
}
