package org.pastalab.fray.core.ga.eval

/** For [ChangedCodeTest]: its diff changes one line of [changed]. */
class ChangedFixture {
  @JvmField var a = 0
  @JvmField var b = 0

  fun changed() {
    a = 1 // the changed line
  }

  fun unchanged() {
    b = 2
  }

  fun spanned() {
    b = 3
    // between the statements
    b = 4
  }
}
