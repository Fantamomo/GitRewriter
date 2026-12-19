package com.fantamomo.git.rewriter

import java.io.ByteArrayOutputStream
import java.io.PrintStream
import kotlin.test.Test
import kotlin.test.assertEquals

class MainTest {
    @Test
    fun printsHelloWorld() {
        val out = ByteArrayOutputStream()
        val original = System.out
        System.setOut(PrintStream(out, true))
        try {
            main()
        } finally {
            System.setOut(original)
        }
        assertEquals("Hello, World!", out.toString().trim())
    }
}
