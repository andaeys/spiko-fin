package com.spiko.fin

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication

@SpringBootApplication
class SpikoFinApplication

@Suppress("SpreadOperator")
fun main(args: Array<String>) {
    runApplication<SpikoFinApplication>(*args)
}
