package com.rimermike.virus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CommandExecutionTest {
    @Test fun validatorAllowsOnlyKnownCommandsAndBoundedArguments() {
        assertTrue(CommandValidator.validate("echo hello VIRUS").isSuccess)
        assertTrue(CommandValidator.validate("cat \"notes.txt\"").isSuccess)
        assertTrue(CommandValidator.validate("stat notes.txt").isSuccess)
        assertTrue(CommandValidator.validate("head notes.txt").isSuccess)
        assertTrue(CommandValidator.validate("grep \"virus text\" notes.txt").isSuccess)
        assertTrue(CommandValidator.validate("find docs").isSuccess)
        assertFalse(CommandValidator.validate("grep only-one-argument").isSuccess)
        assertFalse(CommandValidator.validate("rm -rf files").isSuccess)
        assertFalse(CommandValidator.validate("ls a b").isSuccess)
        assertFalse(CommandValidator.validate("echo hi; id").isSuccess)
        assertFalse(CommandValidator.validate("echo $(id)").isSuccess)
        assertFalse(CommandValidator.validate("echo \"unterminated").isSuccess)
    }

    @Test fun scriptRunnerExecutesValidatedLinesInOrderAndStopsOnInvalidLine() {
        val executed = mutableListOf<String>()
        val runner = ScriptRunner { command -> executed += command; "ok:$command" }
        val result = runner.run(listOf("echo first", "pwd", "echo third"))
        assertEquals(listOf("echo first", "pwd", "echo third"), executed)
        assertTrue(result.contains("ok:echo first"))
        assertTrue(result.contains("ok:echo third"))

        executed.clear()
        val rejected = runner.run(listOf("echo safe", "rm -rf files", "echo skipped"))
        assertEquals(listOf("echo safe"), executed)
        assertTrue(rejected.contains("отклонён"))
    }

    @Test fun scriptRunnerLimitsNumberOfCommands() {
        val runner = ScriptRunner { "ran" }
        assertTrue(runner.run(List(11) { "pwd" }).contains("10 командам"))
    }

    @Test fun processMonitorCapturesOutputAndExitStatus() {
        val result = ProcessMonitor.run(listOf("/bin/sh", "-c", "printf virus; exit 3"), File("."))
        assertEquals("virus", result.output)
        assertEquals(3, result.exitCode)
        assertFalse(result.timedOut)
    }

    @Test fun resultParserReportsExitCodeAndTruncation() {
        val text = CommandResultParser.format(ProcessResult("output", 7, false, true))
        assertTrue(text.contains("Код завершения: 7"))
        assertTrue(text.contains("обрезан"))
    }
}
