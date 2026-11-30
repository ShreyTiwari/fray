package org.pastalab.fray.core.ga.trace

import java.io.File
import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.pastalab.fray.core.concurrency.operations.Operation

class EventNamerTest {
  @Test
  fun everyOperationClassIsMapped() {
    val root = File(Operation::class.java.protectionDomain.codeSource.location.toURI())
    val operations =
        root
            .walkTopDown()
            .filter { it.extension == "class" }
            .map {
              it.relativeTo(root).invariantSeparatorsPath.removeSuffix(".class").replace('/', '.')
            }
            .mapNotNull {
              runCatching { Class.forName(it, false, javaClass.classLoader) }.getOrNull()
            }
            .filter {
              Operation::class.java.isAssignableFrom(it) && !Modifier.isAbstract(it.modifiers)
            }
            .toList()
    assertTrue(operations.size >= 20, "found only ${operations.size} operation classes")
    assertEquals(emptyList(), operations.filter { it !in EventNamer.OPERATIONS }.map { it.name })
  }
}
