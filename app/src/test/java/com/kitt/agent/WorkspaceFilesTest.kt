package com.kitt.agent

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream

class WorkspaceFilesTest {
    @Test
    fun rejectsControlAndTraversalNames() {
        assertEquals("Main.java", WorkspaceFiles.checkedName("Main.java"))
        for (name in listOf("../Main.java", "/Main.java", ".kitt-router.json", "a\\b.kt", "token.pem", "payload.apk", "a..b.kt")) {
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                WorkspaceFiles.checkedName(name)
            }
        }
    }

    @Test
    fun rejectsOversizedAndBinaryDocuments() {
        val exact = ByteArray(WorkspaceFiles.MAX_BYTES) { 65 }
        assertArrayEquals(exact, WorkspaceFiles.readText(ByteArrayInputStream(exact)))
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            WorkspaceFiles.readText(ByteArrayInputStream(ByteArray(WorkspaceFiles.MAX_BYTES + 1) { 65 }))
        }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            WorkspaceFiles.readText(ByteArrayInputStream(byteArrayOf(65, 0, 66)))
        }
        org.junit.Assert.assertThrows(java.nio.charset.CharacterCodingException::class.java) {
            WorkspaceFiles.readText(ByteArrayInputStream(byteArrayOf(0xC0.toByte(), 0xAF.toByte())))
        }
    }
}
