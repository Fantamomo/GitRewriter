package com.fantamomo.git.rewriter.util

class CountingSequence<T>(val sequence: Sequence<T>, val onElement: () -> Unit) : Sequence<T> {
    override fun iterator(): Iterator<T> = CountingIterator(sequence.iterator())

    private inner class CountingIterator(val iterator: Iterator<T>) : Iterator<T> {
        override fun next(): T {
            val next = iterator.next()
            onElement()
            return next
        }

        override fun hasNext() = iterator.hasNext()
    }
}

fun <T> Sequence<T>.counting(onElement: () -> Unit): Sequence<T> = CountingSequence(this, onElement)