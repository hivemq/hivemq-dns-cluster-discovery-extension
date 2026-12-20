import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.api.tasks.testing.logging.TestLogEvent

plugins {
    alias(libs.plugins.hivemq.extension)
    alias(libs.plugins.hivemq.license)
    alias(libs.plugins.defaults)
    alias(libs.plugins.oci)
    alias(libs.plugins.spotless)
}

group = "com.hivemq.extensions"
description = "Cluster discovery extension using round-robin DNS A records"

hivemqExtension {
    name = "DNS Cluster Discovery Extension"
    author = "HiveMQ"
    priority = 1000
    startPriority = 10000
    sdkVersion = libs.versions.hivemq.extensionSdk

    resources {
        from("LICENSE")
        // the jar's SBOM and the license report, in the zip and so in the platform's dns image that unpacks it
        from(tasks.generateSbom) { into("sbom") }
        from(tasks.updateThirdPartyLicenses) { into("third-party-licenses") }
    }
}

hivemqLicense {
    projectName.set("HiveMQ DNS Cluster Discovery Extension")
    // generated at build time and packed into the zip, so the report cannot fall behind the dependencies
    thirdPartyLicenseDirectory.set(layout.buildDirectory.dir("third-party-licenses"))
    // OWNER's parent POM says "The BSD License", read as BSD-4-Clause; its LICENSE file is BSD-3-Clause
    overriddenLicenses.put("org.aeonbits.owner:owner", "BSD-3-Clause")
    // the extension's own license, written on the SBOM's top-level component
    sbomLicenseName.set("Apache-2.0")
    sbomLicenseUrl.set("https://www.apache.org/licenses/LICENSE-2.0")
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

tasks.compileJava {
    javaCompiler = javaToolchains.compilerFor {
        languageVersion = JavaLanguageVersion.of(11)
    }
}

dependencies {
    compileOnly(libs.jetbrains.annotations)
    implementation(libs.owner)
    implementation(libs.netty.resolver.dns)
    implementation(libs.commonsValidator)
}

oci {
    registries {
        dockerHub {
            optionalCredentials()
        }
    }
    imageMapping {
        mapModule("com.hivemq", "hivemq-enterprise") {
            toImage("hivemq/hivemq4")
        }
    }
    imageDefinitions {
        register("main") {
            allPlatforms {
                dependencies {
                    runtime("com.hivemq:hivemq-enterprise:latest") { isChanging = true }
                }
                layer("main") {
                    contents {
                        permissions("opt/hivemq/", 0b111_111_101)
                        permissions("opt/hivemq/extensions/", 0b111_111_101)
                        into("opt/hivemq/extensions") {
                            permissions("*/", 0b111_111_101)
                            permissions("*/hivemq-extension.xml", 0b110_110_100)
                            permissions("*/conf/", 0b111_111_101)
                            permissions("*/conf/config.properties", 0b110_110_100)
                            from(zipTree(tasks.hivemqExtensionZip.flatMap { it.archiveFile }))
                        }
                    }
                }
            }
        }
        register("integrationTest") {
            allPlatforms {
                dependencies {
                    runtime(project())
                    runtime("com.hivemq.extensions:hivemq-prometheus-extension")
                }
            }
        }
    }
}

// see https://javadoc.io/doc/org.mockito/mockito-core/latest/org.mockito/org/mockito/Mockito.html#0.3
val mockitoAgent = configurations.create("mockitoAgent") {
    isCanBeConsumed = false
    isCanBeResolved = true
}
dependencies {
    mockitoAgent(libs.mockito) { isTransitive = false }
}
class MockitoAgentArgumentProvider(@get:Classpath val agentJar: FileCollection) : CommandLineArgumentProvider {
    override fun asArguments(): Iterable<String> = listOf("-javaagent:${agentJar.singleFile}")
}

@Suppress("UnstableApiUsage")
testing {
    suites {
        withType<JvmTestSuite> {
            useJUnitJupiter(libs.versions.junit.jupiter)
            targets.configureEach {
                testTask {
                    jvmArgumentProviders.add(MockitoAgentArgumentProvider(mockitoAgent))
                    // see https://netty.io/wiki/java-24-and-sun.misc.unsafe.html
                    jvmArgs("--enable-native-access=ALL-UNNAMED", "--sun-misc-unsafe-memory-access=allow")
                }
            }
        }
        "test"(JvmTestSuite::class) {
            dependencies {
                compileOnly(libs.jetbrains.annotations)
                implementation(libs.assertj)
                implementation(libs.mockito)
                implementation(libs.mockito.junitJupiter)
                implementation(libs.logback.classic)
            }
            targets.configureEach {
                testTask {
                    testLogging {
                        events = setOf(
                            TestLogEvent.STARTED,
                            TestLogEvent.PASSED,
                            TestLogEvent.SKIPPED,
                            TestLogEvent.FAILED,
                            TestLogEvent.STANDARD_ERROR,
                        )
                        exceptionFormat = TestExceptionFormat.FULL
                        showStandardStreams = true
                    }
                    reports {
                        junitXml.isOutputPerTestCase = true
                    }
                }
            }
        }
        "integrationTest"(JvmTestSuite::class) {
            dependencies {
                compileOnly(libs.jetbrains.annotations)
                implementation(libs.testcontainers)
                implementation(libs.testcontainers.hivemq)
                implementation(libs.assertj)
                implementation(libs.gradleOci.junitJupiter)
                implementation(libs.apacheDS.dns)
                runtimeOnly(libs.logback.classic)
            }
            oci.of(this) {
                imageDependencies {
                    runtime(project()) {
                        capabilities { requireFeature("integration-test") }
                    }.tag("latest")
                }
            }
        }
    }
}

spotless {
    java {
        targetExclude("src/integrationTest/java/com/hivemq/extensions/cluster/discovery/dns/TestDnsServer.java")
        licenseHeaderFile(rootDir.resolve("HEADER"))
        eclipse().configFile(rootDir.resolve("eclipse-formatter.xml"))
        endWithNewline()
        formatAnnotations()
        importOrder("", "javax|java", "\\#")
        removeUnusedImports()
        trimTrailingWhitespace()
    }
    format("misc") {
        target("**/*.md", "**/*.yml", "**/*.yaml", "**/*.xml", "**/*.properties", "**/*.kts")
        targetExclude("**/.claude/**", "**/.idea/**", "**/build/**", "eclipse-formatter.xml")
        trimTrailingWhitespace()
        endWithNewline()
        leadingTabsToSpaces(4)
    }
}

// configure reproducible builds
tasks.withType<AbstractArchiveTask>().configureEach {
    // normalize file permissions for reproducibility
    // files: 0644 (rw-r--r--), directories: 0755 (rwxr-xr-x)
    filePermissions {
        unix("0644")
    }
    dirPermissions {
        unix("0755")
    }
}

tasks.withType<JavaCompile>().configureEach {
    // ensure consistent compilation across different JDK versions
    options.compilerArgs.addAll(listOf(
        // include parameter names for reflection (improves consistency)
        "-parameters"
    ))
}
