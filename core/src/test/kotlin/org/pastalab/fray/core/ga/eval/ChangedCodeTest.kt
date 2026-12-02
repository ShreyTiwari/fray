package org.pastalab.fray.core.ga.eval

import java.nio.file.Path
import java.util.IdentityHashMap
import kotlin.io.path.readLines
import kotlin.test.Test
import kotlin.test.assertEquals
import org.pastalab.fray.core.concurrency.operations.MemoryOperation
import org.pastalab.fray.core.concurrency.operations.Operation
import org.pastalab.fray.core.ga.config.EvaluatorConfig
import org.pastalab.fray.core.ga.config.Role
import org.pastalab.fray.core.ga.config.ScopeConfig
import org.pastalab.fray.core.ga.trace.Event
import org.pastalab.fray.core.ga.trace.EventId
import org.pastalab.fray.core.ga.trace.Op
import org.pastalab.fray.core.ga.trace.Outcome
import org.pastalab.fray.core.ga.trace.Resource
import org.pastalab.fray.core.ga.trace.ResourceKind
import org.pastalab.fray.core.ga.trace.RunTrace
import org.pastalab.fray.core.ga.trace.Site
import org.pastalab.fray.core.ga.trace.ThreadId
import org.pastalab.fray.runtime.MemoryOpType

class ChangedCodeTest {
  private val fixture = ChangedFixture::class.java.name
  private val source = Path.of("src/test/kotlin/" + fixture.replace('.', '/') + ".kt")
  private val classes =
      Path.of(ChangedFixture::class.java.protectionDomain.codeSource.location.toURI())

  private fun lineOf(text: String) = source.readLines().indexOfFirst { it.contains(text) } + 1

  private fun diff(hunk: String): String {
    val path = "core/$source"
    return "diff --git a/$path b/$path\n--- a/$path\n+++ b/$path\n$hunk\n"
  }

  /** A diff that rewrites the marked line of [ChangedFixture], as `git diff` prints it. */
  private fun diff(): String {
    val line = lineOf("// the changed line")
    return diff(
        "@@ -$line,1 +$line,1 @@\n-    a = 0 // the changed line\n+    a = 1 // the changed line"
    )
  }

  @Test
  fun aDeletionWithAnEmptyNewRangeMapsToTheLineAfterIt() {
    // `git diff -U0` deleting the first statement of `unchanged`: the new range starts at the line
    // before the deletion, the method's declaration, which has no line table entry.
    val declaration = lineOf("fun unchanged()")
    val changed =
        ChangedCode.parse(
            diff("@@ -${declaration + 1} +$declaration,0 @@\n-    a = 5"),
            listOf(classes),
        )
    assertEquals(setOf("$fixture.unchanged"), changed.methods)
  }

  @Test
  fun aChangedLineBetweenStatementsMapsToItsMethod() {
    val line = lineOf("// between the statements")
    val changed =
        ChangedCode.parse(
            diff("@@ -$line,1 +$line,1 @@\n-    // between\n+    // between the statements"),
            listOf(classes),
        )
    assertEquals(setOf("$fixture.spanned"), changed.methods)
  }

  @Test
  fun changedLinesMapToMethodsAndFields() {
    val changed = ChangedCode.parse(diff(), listOf(classes))
    assertEquals(setOf("$fixture.changed"), changed.methods)
    assertEquals(setOf("$fixture#a"), changed.fields)
  }

  @Test
  fun scopeKeepsOnlyChangedSites() {
    val coverage =
        Coverage(
            EvaluatorConfig(
                "hb",
                "coverage",
                kind = "hb_edge",
                role = Role.OBJECTIVE,
                scope = ScopeConfig(changed = true),
            ),
            ChangedCode.parse(diff(), listOf(classes)),
        )
    val x = Resource(ResourceKind.FIELD, "C#x")
    val y = Resource(ResourceKind.FIELD, "C#y")
    val a = Resource(ResourceKind.FIELD, "$fixture#a")
    fun id(t: String, site: String, op: Op, r: Resource) =
        EventId(ThreadId(t, t), Site(site), op, r, 0)
    val elsewhere = id("t1", "Other.m1", Op.WRITE, x) to id("t2", "Other.m2", Op.READ, x)
    val atChangedSite =
        id("t1", "$fixture.changed", Op.WRITE, y) to id("t2", "Other.m2", Op.READ, y)
    val onChangedField = id("t1", "Other.m1", Op.WRITE, a) to id("t2", "Other.m2", Op.READ, a)
    val operations = IdentityHashMap<Event, Operation?>()
    val events =
        listOf(elsewhere, atChangedSite, onChangedField).flatMapIndexed { i, (w, r) ->
          listOf(
              Event(2 * i, w).also {
                operations[it] = MemoryOperation(i, MemoryOpType.MEMORY_WRITE)
              },
              Event(2 * i + 1, r).also {
                operations[it] = MemoryOperation(i, MemoryOpType.MEMORY_READ)
              },
          )
        }
    val trace =
        RunTrace(emptyList(), events, emptyList(), emptyList(), null, Outcome.Pass, operations)
    assertEquals(
        setOf(
            Coverage.hbEdge(atChangedSite.first, atChangedSite.second, false),
            Coverage.hbEdge(onChangedField.first, onChangedField.second, false),
        ),
        coverage.extract(trace).features.keys,
    )
  }
}
