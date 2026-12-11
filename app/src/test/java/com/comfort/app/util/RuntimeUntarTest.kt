package com.comfort.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** PythonRuntime.untarTo on a tar written by Python's tarfile, as tools/runtime_zst.py writes the
 * runtime: a directory, a file over one block, a symlink, and a path long enough to need ustar's
 * prefix field. */
class RuntimeUntarTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun unpacksWhatTheToolWrites() {
        val dest = tmp.newFolder("root")
        javaClass.classLoader!!.getResourceAsStream("runtime_sample.tar")!!.use { PythonRuntime.untarTo(it, dest) }
        assertTrue(File(dest, "usr/lib").isDirectory)
        assertEquals(1300L, File(dest, "usr/lib/libz.so.1.3").length())
        // A symlink comes out as a small file naming its target, as from the zip (fixBrokenSymlinks).
        assertEquals("libz.so.1.3", File(dest, "usr/lib/libz.so").readText())
        val long = "usr/lib/python3.14/site-packages/" + "a".repeat(60) + "/" + "b".repeat(60) + "/module.py"
        assertEquals("print(1)\n", File(dest, long).readText())
    }

    @Test(expected = SecurityException::class)
    fun refusesAPathOutside() {
        val header = ByteArray(512)
        "../evil.txt".toByteArray().copyInto(header)
        "0000000".toByteArray().copyInto(header, 124)
        header[156] = '0'.code.toByte()
        PythonRuntime.untarTo((header + ByteArray(1024)).inputStream(), tmp.newFolder("root2"))
    }
}
