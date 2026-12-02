import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm") version "2.0.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21"
    id("org.jetbrains.kotlin.plugin.serialization") version "2.0.21"
    id("org.jetbrains.compose") version "1.7.3"
}

group = "com.sysadminpro"
version = "1.1.0"

kotlin { jvmToolchain(17) }

/*
 * The Windows app shares the platform-neutral code of the Android app (protocol clients, terminal emulator,
 * data model, SSH/Mosh/Telnet session manager, tunnels, security engine, reports, backup) straight from
 * ../app/src/main/java. Windows-specific replacements live in src/main/kotlin/platform and shim.
 */
val shared = listOf(
    "core/db/Entities.kt", "core/db/Daos.kt", "core/prefs/Settings.kt",
    "core/security/PasswordCrypto.kt", "core/security/VaultRepository.kt",
    "core/util/Format.kt", "core/util/ActivityLogger.kt",
    "feature/network/NetModels.kt", "feature/network/NetTools.kt", "feature/network/DnsClient.kt", "feature/network/SubnetCalc.kt",
    "feature/reports/ReportModel.kt", "feature/reports/ReportBuilder.kt", "feature/reports/Renderers.kt", "feature/reports/PdfReportRenderer.kt",
    "feature/security/Checks.kt", "feature/security/SecurityEngine.kt", // still used by reports/backup data
    "feature/ssh/SshManager.kt", "feature/tunnels/TunnelManager.kt", "feature/folders/FolderRepository.kt", "feature/backup/BackupManager.kt",
    "feature/terminal/TerminalEmulator.kt", "feature/terminal/TerminalTheme.kt",
    "proto/**",
).map { "com/sysadminpro/mobile/$it" }

sourceSets {
    main {
        kotlin {
            srcDir("../app/src/main/java")
            include("shim/**", "platform/**", "desk/**")
            include(shared)
        }
    }
    test {
        kotlin {
            srcDir("../app/src/test/java")
            include("desk/**", "com/sysadminpro/mobile/IntegrationTest.kt")
        }
    }
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("com.hierynomus:sshj:0.39.0")
    implementation("org.bouncycastle:bcprov-jdk18on:1.78.1")
    implementation("org.bouncycastle:bcpkix-jdk18on:1.78.1")
    implementation("javax.inject:javax.inject:1")
    implementation("net.java.dev.jna:jna-platform:5.14.0")
    implementation("org.apache.pdfbox:pdfbox:3.0.3")
    implementation("net.sf.kxml:kxml2:2.3.0")
    implementation("org.slf4j:slf4j-nop:2.0.13")
    implementation("org.jetbrains.pty4j:pty4j:0.13.4")
    implementation("org.snmp4j:snmp4j:3.9.1")
    implementation("org.pcap4j:pcap4j-core:1.8.2")
    implementation("org.pcap4j:pcap4j-packetfactory-static:1.8.2")

    testImplementation(kotlin("test"))
    testImplementation("junit:junit:4.13.2")
    testImplementation(compose.desktop.uiTestJUnit4)
}

tasks.test {
    useJUnit()
    testLogging { events("passed", "skipped", "failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}

compose.desktop {
    application {
        mainClass = "desk.MainKt"
        jvmArgs += listOf(
            "-Xms256m", "-Xmx1g",
            "-Dfile.encoding=UTF-8",
            // Low-pause GC with a fixed young gen reduces stutter in the UI thread.
            "-XX:+UseG1GC", "-XX:MaxGCPauseMillis=20", "-XX:+ParallelRefProcEnabled",
            // Skip bytecode verification for our own classes (tiny startup win).
            "-Xverify:none",
            // Skiko prefers Direct3D on Windows which is the fastest path.
            "-Dskiko.renderApi=DIRECT3D",
        )
        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Exe)
            packageName = "SysAdmin Pro"
            packageVersion = "1.1.0"
            description = "SysAdmin Pro — remote administration, network diagnostics and security toolkit"
            vendor = "Ali Hadid"
            copyright = "© 2026 Ali Hadid"
            includeAllModules = true
            windows {
                menuGroup = "SysAdmin Pro"
                upgradeUuid = "7d2c3f8e-4b1a-4e2f-9c63-5a1b2d8e9f10"
                shortcut = true
                menu = true
                dirChooser = true
                perUserInstall = true
                iconFile.set(project.file("icon.ico"))
            }
        }
        buildTypes.release.proguard { isEnabled.set(false) }
    }
}
