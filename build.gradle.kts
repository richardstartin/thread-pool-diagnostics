import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import java.util.zip.ZipFile

plugins {
    java
    `maven-publish`
    signing
    id("com.gradleup.shadow") version "9.1.0"
    id("com.gradleup.nmcp") version "1.4.3"
}

// The version comes from gradle.properties; releases override it with -Pversion=X.Y.Z.
group = "io.github.richardstartin"
val artifactName = "threadpool-diagnostics"
val isRelease = !version.toString().endsWith("-SNAPSHOT")

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(17)
    }
    withSourcesJar()
    withJavadocJar()
}

repositories {
    mavenCentral()
}

// Compiled against the main classes, but run with the agent jar only: at runtime the agent's
// classes must come from the bootstrap class path, exactly as in production.
val integrationTest: SourceSet = sourceSets.create("integrationTest") {
    compileClasspath += sourceSets.main.get().output
}

configurations[integrationTest.implementationConfigurationName].extendsFrom(configurations.testImplementation.get())
configurations[integrationTest.runtimeOnlyConfigurationName].extendsFrom(configurations.testRuntimeOnly.get())

dependencies {
    implementation("org.ow2.asm:asm:9.8")

    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testImplementation("org.ow2.asm:asm-util:9.8")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile>().configureEach {
    options.release = 17
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:all,-serial,-processing", "-Werror"))
}

// Native libraries produced by native/build.sh (Docker). Override with -PnativeDir=...
val nativeDir: Directory = layout.projectDirectory.dir(providers.gradleProperty("nativeDir").getOrElse("build/native"))
val nativeTargets = listOf("linux-x86_64-glibc", "linux-aarch64-glibc", "linux-x86_64-musl", "linux-aarch64-musl")

tasks.register<Exec>("buildNative") {
    group = "build"
    description = "Builds libtpd.so for all Linux targets with Docker."
    inputs.dir("native").withPropertyName("sources")
    outputs.dir(nativeDir)
    commandLine("native/build.sh", nativeDir.asFile.absolutePath)
}

val verifyNative = tasks.register("verifyNative") {
    description = "Fails unless every native target is present (-PrequireNative=true wires this into the agent jar)."
    val dir = nativeDir.asFile
    doLast {
        val missing = nativeTargets.filter { !File(dir, "$it/libtpd.so").isFile }
        if (missing.isNotEmpty()) throw GradleException("missing native libraries in $dir: $missing (run ./gradlew buildNative, or collect them from CI)")
    }
}

// Releases must carry every native library: publishing implies -PrequireNative=true.
val requireNative = isRelease || providers.gradleProperty("requireNative").map { it.toBoolean() }.getOrElse(false)

tasks.jar {
    archiveClassifier = "plain"
}

tasks.javadoc {
    (options as StandardJavadocDocletOptions).addStringOption("Xdoclint:all,-missing", "-quiet")
}

val agentJar = tasks.named<ShadowJar>("shadowJar") {
    archiveFileName = "thread-pool-diagnostics-agent.jar"
    archiveClassifier = ""
    relocate("org.objectweb.asm", "threadpool.diagnostics.shaded.asm")
    exclude("module-info.class", "META-INF/versions/**", "META-INF/maven/**")
    from(nativeDir) {
        include("*/libtpd.so")
        into("native")
    }
    manifest {
        attributes(
            "Premain-Class" to "threadpool.diagnostics.premain.Premain",
            "Agent-Class" to "threadpool.diagnostics.premain.Premain",
            "Can-Redefine-Classes" to "false",
            "Can-Retransform-Classes" to "false",
            "Implementation-Title" to "thread-pool-diagnostics",
            "Implementation-Version" to project.version,
        )
    }
    if (requireNative) {
        dependsOn(verifyNative)
    }
}

val verifyAgentJar = tasks.register("verifyAgentJar") {
    group = "verification"
    description = "Checks the agent jar's manifest, shading and bundled native libraries."
    val jar = agentJar.flatMap { it.archiveFile }
    val strict = requireNative
    inputs.file(jar)
    doLast {
        ZipFile(jar.get().asFile).use { zip ->
            val entries = zip.entries().asSequence().map { it.name }.toList()
            val manifest = zip.getInputStream(zip.getEntry("META-INF/MANIFEST.MF")).bufferedReader().readText()
            val problems = mutableListOf<String>()
            if (!manifest.contains("Premain-Class: threadpool.diagnostics.premain.Premain")) problems += "no Premain-Class"
            if (entries.any { it.startsWith("org/objectweb/asm/") }) problems += "unrelocated ASM classes"
            val natives = nativeTargets.filter { "native/$it/libtpd.so" !in entries }
            if (strict && natives.isNotEmpty()) problems += "missing native libraries $natives"
            if (problems.isNotEmpty()) throw GradleException("${jar.get().asFile.name}: $problems")
            logger.lifecycle("agent jar OK: ${nativeTargets.size - natives.size}/${nativeTargets.size} native libraries")
        }
    }
}

tasks.assemble { dependsOn(agentJar) }
tasks.check { dependsOn(verifyAgentJar) }

// ---- publishing: io.github.richardstartin:threadpool-diagnostics ----

publishing {
    publications {
        create<MavenPublication>("maven") {
            artifactId = artifactName
            // The shaded agent jar is the artifact: ASM is relocated inside it, so the POM has no dependencies.
            artifact(agentJar)
            artifact(tasks.named("sourcesJar"))
            artifact(tasks.named("javadocJar"))
            pom {
                name = "thread-pool-diagnostics"
                description = "A Java agent that recommends ThreadPoolExecutor sizes and CPU counts from task " +
                    "tracing and per-thread CPU time."
                url = "https://github.com/richardstartin/thread-pool-diagnostics"
                licenses {
                    license {
                        name = "The Apache License, Version 2.0"
                        url = "https://www.apache.org/licenses/LICENSE-2.0.txt"
                    }
                }
                developers {
                    developer {
                        id = "richardstartin"
                        name = "Richard Startin"
                        url = "https://github.com/richardstartin"
                    }
                }
                scm {
                    connection = "scm:git:https://github.com/richardstartin/thread-pool-diagnostics.git"
                    developerConnection = "scm:git:ssh://git@github.com/richardstartin/thread-pool-diagnostics.git"
                    url = "https://github.com/richardstartin/thread-pool-diagnostics"
                }
            }
        }
    }
    repositories {
        // For inspecting exactly what would be uploaded: ./gradlew publishMavenPublicationToStagingRepository
        maven {
            name = "staging"
            url = uri(layout.buildDirectory.dir("staging-repo"))
        }
    }
}

// Keys come from ORG_GRADLE_PROJECT_signingInMemoryKey / ORG_GRADLE_PROJECT_signingInMemoryKeyPassword
// (an ASCII-armored secret key). Without a key, snapshots are left unsigned.
val signingKey = providers.gradleProperty("signingInMemoryKey")
signing {
    if (signingKey.isPresent) {
        useInMemoryPgpKeys(signingKey.get(), providers.gradleProperty("signingInMemoryKeyPassword").orNull)
    }
    isRequired = isRelease
    sign(publishing.publications["maven"])
}

// Credentials: a Central Portal user token, from ORG_GRADLE_PROJECT_centralPortalUsername/Password.
// USER_MANAGED leaves the validated deployment for a manual "Publish" in the portal; AUTOMATIC releases it.
nmcp {
    publishAllPublicationsToCentralPortal {
        username = providers.gradleProperty("centralPortalUsername")
        password = providers.gradleProperty("centralPortalPassword")
        publishingType = providers.gradleProperty("centralPublishingType").orElse("USER_MANAGED")
    }
}

gradle.taskGraph.whenReady {
    if (allTasks.any { it.name == "publishAllPublicationsToCentralPortal" }) {
        val problems = mutableListOf<String>()
        if (!isRelease) problems += "version $version is a snapshot; pass -Pversion=X.Y.Z"
        if (!signingKey.isPresent) problems += "no signing key (signingInMemoryKey)"
        if (!providers.gradleProperty("centralPortalUsername").isPresent) problems += "no centralPortalUsername"
        if (!providers.gradleProperty("centralPortalPassword").isPresent) problems += "no centralPortalPassword"
        if (problems.isNotEmpty()) throw GradleException("cannot release to Maven Central: $problems")
    }
}

tasks.test {
    useJUnitPlatform()
}

// A self-contained workload jar for running the end-to-end check inside Linux containers.
tasks.register<Jar>("smokeJar") {
    archiveFileName = "thread-pool-diagnostics-smoke.jar"
    from(integrationTest.output)
    exclude("**/*Test.class", "**/*Test$*.class")
    manifest { attributes("Main-Class" to "threadpool.diagnostics.it.SmokeMain") }
}

val testJdks = listOf(17, 21, 25)
val integrationTests = testJdks.map { jdk ->
    tasks.register<Test>("integrationTestJdk$jdk") {
        group = "verification"
        description = "Runs the integration tests on JDK $jdk with the agent attached."
        testClassesDirs = integrationTest.output.classesDirs
        classpath = integrationTest.runtimeClasspath
        javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(jdk) }
        useJUnitPlatform()
        val jar = agentJar.flatMap { it.archiveFile }
        inputs.file(jar).withPropertyName("agentJar")
        jvmArgumentProviders.add(CommandLineArgumentProvider {
            listOf("-javaagent:${jar.get().asFile.absolutePath}=quiet=true,minTasks=50,jfrStatisticsSeconds=1,jfrSummarySeconds=1")
        })
        if (jdk >= 24) jvmArgs("--enable-native-access=ALL-UNNAMED")
        testLogging { events("passed", "skipped", "failed"); showStandardStreams = true }
    }
}

val integrationTestAll = tasks.register("integrationTestAll") {
    group = "verification"
    description = "Runs the integration tests on every supported JDK."
    dependsOn(integrationTests)
}
tasks.check { dependsOn(integrationTestAll) }
