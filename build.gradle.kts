plugins {
    id("java")
    id("application")
}

group = "org.vonlex"
version = "1.0-SNAPSHOT"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
        vendor = JvmVendorSpec.AZUL  // Zulu JDK
    }
}

application {
    mainClass.set("org.vonlex.TradingBot")
}

repositories {
    mavenCentral()
}

dependencies {
    // https://mvnrepository.com/artifact/org.agrona/agrona
    implementation("org.agrona:agrona:2.2.4")
    // https://mvnrepository.com/artifact/com.fasterxml.jackson.core/jackson-core
    implementation("com.fasterxml.jackson.core:jackson-databind:2.18.3")
    implementation("org.java-websocket:Java-WebSocket:1.6.0")

    //netty
    implementation("io.netty:netty-all:4.2.6.Final")
    // Netty native SSL support for better performance
    implementation("io.netty:netty-tcnative-boringssl-static:2.0.66.Final")

    // SLF4J logging dependencies
    implementation("org.slf4j:slf4j-api:2.0.9")
    implementation("ch.qos.logback:logback-classic:1.5.13")
    
    // Bouncy Castle for simple Ed25519 crypto (like Python cryptography library)
    implementation("org.bouncycastle:bcprov-jdk18on:1.78.1")
    implementation("org.bouncycastle:bcpkix-jdk18on:1.78.1")

    testImplementation(platform("org.junit:junit-bom:5.10.0"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// Create fat JAR for deployment
tasks.jar {
    archiveFileName.set("trading-bot.jar")
    manifest {
        attributes["Main-Class"] = "org.vonlex.TradingBot"
        attributes["Add-Opens"] = "java.base/jdk.internal.misc java.base/java.nio java.base/sun.nio.ch java.base/java.lang java.base/java.util java.base/java.io"
        attributes["Add-Exports"] = "java.base/jdk.internal.misc java.base/sun.nio.ch"
    }
    from(configurations.runtimeClasspath.get().map { if (it.isDirectory) it else zipTree(it) })
    from(sourceSets.main.get().output)
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE

    // Exclude signature files to prevent SecurityException
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
}

tasks.withType<JavaExec> {
    jvmArgs = listOf(
        "--add-opens", "java.base/jdk.internal.misc=ALL-UNNAMED",
        "--add-opens", "java.base/java.nio=ALL-UNNAMED",
        "--add-opens", "java.base/sun.nio.ch=ALL-UNNAMED",
        "--add-opens", "java.base/java.lang=ALL-UNNAMED",
        "--add-opens", "java.base/java.util=ALL-UNNAMED",
        "--add-opens", "java.base/java.io=ALL-UNNAMED",
        "--add-exports", "java.base/jdk.internal.misc=ALL-UNNAMED",
        "--add-exports", "java.base/sun.nio.ch=ALL-UNNAMED"
    )
}

fun fetchConfig(project: Project, projectKey: String, sysKey: String, envKey: String?, default: String?): String? {
    val p = project.findProperty(projectKey) as String?
    val s = System.getProperty(sysKey)
    val e = envKey?.let { System.getenv(it) }
    return p ?: s ?: e ?: default
}

data class PropMapping(
    val projectKey: String,
    val sysKey: String,
    val envKey: String?,
    val defaultVal: String?
)

val testPropMappings: List<PropMapping> = listOf(
    PropMapping("symbol",      "test.symbol",      "TEST_SYMBOL",             "BTCUSDT"),
    PropMapping("testnet",     "test.testnet",     null,                      "true"),
    PropMapping("apiKey",      "test.apiKey",      "BINANCE_TEST_API_KEY",    null),
    PropMapping("privateKey",  "test.privateKey",  "BINANCE_TEST_PRIVATE_KEY", null),
    PropMapping("tradeAmount", "test.tradeAmount", null,                       "6.0")
)

fun Test.applyTradingSystemProperties() {
    testPropMappings.forEach { m ->
        val value = fetchConfig(project, m.projectKey, m.sysKey, m.envKey, m.defaultVal)
        if (value != null) systemProperty(m.sysKey, value)
    }
}

tasks.test {
    useJUnitPlatform()
    jvmArgs = listOf(
        "--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED",
        "--add-opens=java.base/java.nio=ALL-UNNAMED",
        "--add-opens=java.base/sun.nio.ch=ALL-UNNAMED"
    )
    applyTradingSystemProperties()
    testLogging {
        events("FAILED", "SKIPPED")
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

// Custom task for easier parameter passing: ./gradlew integrationTest -Psymbol=ETHUSDC -PapiKey=XXX -PprivateKey=/path/key.pem -Ptestnet=true
tasks.register<Test>("integrationTest") {
    group = "verification"
    description = "Runs integration (trading + websocket) tests with provided parameters."
    useJUnitPlatform()
    jvmArgs = tasks.test.get().jvmArgs

    // Apply same properties
    applyTradingSystemProperties()

    filter {
        includeTestsMatching("org.vonlex.test.TradingBotIntegrationTest")
        includeTestsMatching("org.vonlex.test.WebSocketConnectivityTest")
    }

    doFirst {
        if ((systemProperties["test.apiKey"] as String?).isNullOrBlank()) error("Missing API key. Provide -PapiKey or env BINANCE_TEST_API_KEY")
        if ((systemProperties["test.privateKey"] as String?).isNullOrBlank()) error("Missing private key. Provide -PprivateKey or env BINANCE_TEST_PRIVATE_KEY")
    }

    testLogging {
        events("FAILED", "SKIPPED")
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

// Disable only the default `test` task by default so `gradle build` skips unit/integration tests.
// Run tests explicitly with: `./gradlew test -PenableTests` or run integration tests with: `./gradlew integrationTest`.
tasks.named<Test>("test") {
    enabled = project.hasProperty("enableTests")
    if (!enabled) logger.lifecycle("Default test task disabled (enable with -PenableTests)")
}
