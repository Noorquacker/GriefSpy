plugins {
    java
    id("com.gradleup.shadow") version "9.6.1"
}

group = "com.nqind"
version = "1.0.0"

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://maven.playpro.com/")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:26.3.build.273-stable")
    compileOnly("net.coreprotect:coreprotect:24.1") { isTransitive = false }

    // Paper provides Gson, fastutil and the SQLite driver at runtime; tests need them on the classpath.
    testImplementation("io.papermc.paper:paper-api:26.3.build.273-stable")
    testImplementation("org.xerial:sqlite-jdbc:3.49.1.0")
    testImplementation(platform("org.junit:junit-bom:5.13.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java {
    toolchain.languageVersion = JavaLanguageVersion.of(25)
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release = 25
    options.compilerArgs.add("-Xlint:deprecation")
}

tasks.processResources {
    filesMatching("plugin.yml") { expand("version" to project.version) }
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "1g"
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL; showStandardStreams = true }
}

tasks.shadowJar {
    archiveClassifier = ""
    // Nothing third-party is bundled today (Gson, SQLite and fastutil come with Paper); keep the jar minimal.
    minimize()
}

tasks.jar { archiveClassifier = "plain" }
tasks.build { dependsOn(tasks.shadowJar) }
