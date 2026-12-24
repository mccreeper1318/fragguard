import org.gradle.api.artifacts.dsl.LockMode

plugins {
    java
    id("com.gradleup.shadow") version "9.6.1"
}

group = "org.pinnaclesmp"
version = "26.4.1-1.2.3"

// Capture the version during configuration; resource copying must not access Task.project.
val pluginVersion = version.toString()

java {
    // Paper 26.x uses the newer Paper API versioning and currently documents Java 25 for 26.x builds.
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:26.4.1.build.88-beta")
    // Paper provides SQLite JDBC at server runtime; do not shade a conflicting
    // copy into FragGuard. Match Paper 26.4.1 build 88's bundled driver in CI.
    // Recheck this pin against the final stable Paper build (#228).
    compileOnly("org.xerial:sqlite-jdbc:3.49.1.0")
    implementation("org.slf4j:slf4j-nop:2.0.20")

    testImplementation("io.papermc.paper:paper-api:26.4.1.build.88-beta")
    testImplementation("org.xerial:sqlite-jdbc:3.49.1.0")
    testImplementation("org.junit.jupiter:junit-jupiter:6.1.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:6.1.3")
    testImplementation("org.mockito:mockito-core:5.25.0")
}

dependencyLocking {
    lockAllConfigurations()
    lockMode.set(LockMode.STRICT)
}

tasks {
    compileJava {
        options.encoding = "UTF-8"
    }

    test {
        useJUnitPlatform()
        // #172: The isolated compaction scale fixture reads this setting from
        // the test JVM. Declare it as an input so changing the fixture size
        // invalidates Gradle's UP-TO-DATE and build-cache test results.
        val compactionValidationRows = providers.environmentVariable("FG_COMPACTION_VALIDATION_ROWS")
            .orElse("3000")
        inputs.property("fgCompactionValidationRows", compactionValidationRows)
        environment("FG_COMPACTION_VALIDATION_ROWS", compactionValidationRows.get())
        // #216 subprocess crash tests launch a fresh JVM with the same test dependencies.
        systemProperty("fg.test.runtimeClasspath", sourceSets["test"].runtimeClasspath.asPath)
        systemProperty("fg.expectedSqliteJdbc", "3.49.1.0")
        // sqlite-jdbc uses JNI. Explicit access allows tests to pass even when
        // future Java releases deny unapproved native access by default.
        jvmArgs("--enable-native-access=ALL-UNNAMED", "--illegal-native-access=deny")
        // Print the full exception for failures in safety-critical SQLite
        // activation tests; otherwise CI only reports the test source line.
        testLogging {
            events("failed")
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }
    }

    processResources {
        filteringCharset = "UTF-8"
        inputs.property("pluginVersion", pluginVersion)
        filesMatching("plugin.yml") {
            expand("version" to pluginVersion)
        }
    }

    shadowJar {
        archiveClassifier.set("")
        // Leave unrelated duplicates excluded, but pass all service descriptors to the merger.
        duplicatesStrategy = DuplicatesStrategy.EXCLUDE
        mergeServiceFiles()
        filesMatching("META-INF/services/**") {
            duplicatesStrategy = DuplicatesStrategy.INCLUDE
        }
    }

    build {
        dependsOn(shadowJar)
    }
}
