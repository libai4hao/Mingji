// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.probe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The start command carries the monitor's only write path, so the parts a reader would have to trust
 * are checked here: the buffer's permissions, how the config lands, and that nothing a package name
 * contains can reach the shell as a command.
 */
class ProbeLaunchCommandTest {
    @Test
    fun theBufferDirectoryIsPrivateBeforeAnythingIsWritten() {
        val command = command()
        assertTrue(
            command,
            command.contains("umask 077; mkdir -p $DIR && chmod 700 $DIR || exit 1;")
        )
        // The umask has to precede every file the command creates, the config included.
        assertTrue(command.indexOf("umask 077") < command.indexOf("mktemp"))
    }

    @Test
    fun theConfigIsWrittenAsideAndMovedIntoPlace() {
        val command = command(config = """{"k":"v"}""")
        assertTrue(command.contains("config_tmp=\$(mktemp $DIR/.launch-config.XXXXXX) || exit 1;"))
        assertTrue(command.contains("mv -f \"\$config_tmp\" $DIR/config.json || exit 1;"))
        assertTrue(command.contains("'$APK'"))
    }

    @Test
    fun theSupervisorRestartsTheMonitorOnlyOnAnUnexpectedExit() {
        val command = command()
        assertTrue(command.contains("app_process /system/bin --nice-name=mingji_probe com.libai4hao.mingji.probe.ProbeMain"))
        assertTrue(command.contains("[ \$rc -eq 0 ] && break;"))
        assertTrue(command.contains("sleep \$delay;"))
        // The APK going away ends the supervisor too, so it never spins on a missing class path.
        assertTrue(command.contains("[ -f \"\$CLASSPATH\" ] || break;"))
    }

    @Test
    fun rapidExitsBackOffAndASettledRunResetsTheWait() {
        val command = command()
        assertTrue(command.contains("t0=\$(date +%s); "))
        assertTrue(command.contains("elapsed=\$((t1 - t0)); "))
        assertTrue(command.contains("if [ \$elapsed -ge 60 ]; then fails=0; else fails=\$((fails + 1)); fi; "))
        assertTrue(command.contains("if [ \$fails -le 1 ]; then delay=5; "))
        assertTrue(command.contains("elif [ \$fails -eq 2 ]; then delay=30; "))
        assertTrue(command.contains("else delay=300; fi; "))
        // Backoff applies after the exit check, so an intentional stop still leaves at once.
        assertTrue(command.indexOf("[ \$rc -eq 0 ] && break;") < command.indexOf("delay=5;"))
    }

    @Test
    fun theCommandWaitsForTheMonitorToExistBeforeReturning() {
        val command = command()
        assertTrue(command.contains("until pidof mingji_probe >/dev/null 2>&1; do"))
        assertTrue(command.contains("[ \$i -lt 50 ]"))
        assertTrue(command.contains("sleep 0.1;"))
    }

    @Test
    fun theLogIsRotatedBeforeItGrowsPastTheLimit() {
        val command = command()
        assertTrue(command.contains("262144"))
        assertTrue(command.contains("mv -f $DIR/probe.log $DIR/probe.log.1;"))
        // The supervisor and the monitor both append to the new file.
        assertTrue(command.contains("exec </dev/null >>$DIR/probe.log 2>&1;"))
    }

    @Test
    fun theDeveloperSwitchIsCheckedOnlyWhenAsked() {
        assertTrue(command(stopWhenDeveloperOff = true).contains("settings get global development_settings_enabled"))
        assertFalse(command(stopWhenDeveloperOff = false).contains("development_settings_enabled"))
    }

    @Test
    fun aPackageNameThatCouldReachTheShellIsRefused() {
        for (name in listOf("com.x; rm -rf /", "com..x/../y", "", "com.x\nreboot", "com.x'", "com.x ")) {
            try {
                ProbeLaunch.startCommand(APK, name, "{}")
                fail("accepted a package name that is not one: $name")
            } catch (expected: IllegalArgumentException) {
                // The command is built from this name, so anything else must not get that far.
            }
        }
    }

    @Test
    fun theMonitorRefusesANameThatWouldSayWhereItWrites() {
        // The monitor builds its directory from this name before it looks the package up, so the shape
        // of the name is the check, not the lookup that follows it.
        for (name in listOf("", "mingji", "com..x", "com.x/../y", "../data/local/tmp", "com.x y", "com.x\ny", "1com.x", "9.x")) {
            assertFalse(name, ProbeProtocol.isPackageName(name))
        }
        for (name in listOf("com.libai4hao.mingji", "a.b", "com.x_1.y2")) {
            assertTrue(name, ProbeProtocol.isPackageName(name))
        }
    }

    @Test
    fun theLooserComponentShapeStillRefusesWhatTheSystemNeverWrites() {
        // Names read from system output may be one segment (the framework package is `android`).
        for (name in listOf("android", "com.libai4hao.mingji", "com.x_1.y2")) {
            assertTrue(name, ProbeProtocol.isComponentPackageName(name))
        }
        for (name in listOf("", "1android", "com..x", "com.x/../y", "com.x y", "com.x\n", "com.exa-mple.x")) {
            assertFalse(name, ProbeProtocol.isComponentPackageName(name))
        }
    }

    @Test
    fun aQuoteInAPathSurvivesTheShell() {
        assertEquals("'a'\\''b'", ProbeLaunch.quote("a'b"))
    }

    private fun command(config: String = """{"k":"v"}""", stopWhenDeveloperOff: Boolean = true): String =
        ProbeLaunch.startCommand(APK, PACKAGE, config, stopWhenDeveloperOff)

    private companion object {
        const val APK = "/data/app/com.libai4hao.mingji/base.apk"
        const val PACKAGE = "com.libai4hao.mingji"
        val DIR = ProbeProtocol.dataDirectory(PACKAGE)
    }
}
