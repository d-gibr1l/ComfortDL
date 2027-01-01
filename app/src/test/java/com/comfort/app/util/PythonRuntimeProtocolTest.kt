package com.comfort.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PythonRuntimeProtocolTest {

    @Test
    fun parseForkExitLine_standaloneExitMarker() {
        assertEquals(null to 0, PythonRuntime.parseForkExitLine("\u0001exit 0"))
        assertEquals(null to 1, PythonRuntime.parseForkExitLine("\u0001exit 1"))
    }

    @Test
    fun parseForkExitLine_gluedToUnterminatedOutputLine() {
        assertEquals(
            "partial stdout without newline" to 0,
            PythonRuntime.parseForkExitLine("partial stdout without newline\u0001exit 0"),
        )
        assertEquals(
            "[progress] 100%" to 2,
            PythonRuntime.parseForkExitLine("[progress] 100%\u0001exit 2"),
        )
    }

    @Test
    fun parseForkExitLine_ignoresNormalLinesAndInvalidCodes() {
        assertNull(PythonRuntime.parseForkExitLine("[title] Example Video"))
        assertNull(PythonRuntime.parseForkExitLine("\u0001exit nope"))
        assertNull(PythonRuntime.parseForkExitLine("prefix\u0001exit "))
    }

    @Test
    fun parsePidLine_acceptsPositivePidAndRejectsWarningsOrInvalid() {
        assertEquals(4210, PythonRuntime.parsePidLine("\u0001pid 4210"))
        assertNull(PythonRuntime.parsePidLine("WARNING: linker: unused DT entry"))
        assertNull(PythonRuntime.parsePidLine("\u0001pid 0"))
        assertNull(PythonRuntime.parsePidLine("\u0001pid -5"))
        assertNull(PythonRuntime.parsePidLine("\u0001pid abc"))
    }
}
