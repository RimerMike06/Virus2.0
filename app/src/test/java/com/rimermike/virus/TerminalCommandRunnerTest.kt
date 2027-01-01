package com.rimermike.virus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TerminalCommandRunnerTest {
    private val runner = TerminalCommandRunner(File("/tmp/virus-terminal-test"))

    @Test fun supportsSafeBuiltInCommands() {
        assertEquals("/tmp/virus-terminal-test", runner.run("pwd"))
        assertEquals("hello VIRUS", runner.run("echo hello VIRUS"))
    }

    @Test fun rejectsUnknownAndDestructiveCommands() {
        assertTrue(runner.run("rm -rf files").contains("не разрешена"))
        assertTrue(runner.run("mv a b").contains("не разрешена"))
        assertTrue(runner.run("touch new-file").contains("не разрешена"))
    }

    @Test fun confinesFileCommandsToTerminalWorkspace() {
        assertTrue(runner.run("cat ../outside.txt").contains("только файлы внутри"))
        assertTrue(runner.run("ls ../").contains("выходит за пределы"))
    }

    @Test fun rejectsShellChainingAndRedirection() {
        assertTrue(runner.run("pwd; rm -rf .").contains("отключены"))
        assertTrue(runner.run("echo test > file").contains("отключены"))
        assertTrue(runner.run("echo $(id)").contains("отключены"))
    }

    @Test fun extendedInspectionCommandsRejectPathsOutsideWorkspace() {
        assertTrue(runner.run("stat ../outside.txt").contains("за пределы"))
        assertTrue(runner.run("find ../").contains("за пределы"))
        assertTrue(runner.run("grep secret ../outside.txt").contains("только внутри"))
    }

}
