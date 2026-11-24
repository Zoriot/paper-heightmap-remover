plugins {
    application
    java
}

group = "io.github.zoriot"
version = "0.1.0"

repositories {
    mavenCentral()
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

application {
    mainClass = "io.github.zoriot.heightmapremover.Main"
}

tasks.jar {
    description = "Build the thin application JAR."
    group = "build"
    manifest {
        attributes["Main-Class"] = application.mainClass.get()
    }
}

tasks.register<Jar>("fatJar") {
    description = "Build the self-contained executable application JAR."
    group = "build"
    archiveClassifier = "all"
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from(sourceSets.main.get().output)
    dependsOn(configurations.runtimeClasspath)
    from(configurations.runtimeClasspath.get().map { if (it.isDirectory) it else zipTree(it) })
    manifest {
        attributes["Main-Class"] = application.mainClass.get()
    }
}

tasks.test {
    description = "Run the JUnit test suite."
    group = "verification"
    useJUnitPlatform()
}

dependencies {
    implementation(libs.nbt)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}
