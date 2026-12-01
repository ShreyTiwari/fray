package org.pastalab.fray.core.ga.genome

import java.util.Random

/**
 * A [Random] whose i-th request returns the i-th genome draw. Passed to Fray's `ControlledRandom`,
 * it makes any Fray scheduler read its randomness from a genome.
 */
class GenomeRandom(private val drawAt: (Int) -> Double) : Random(0) {
  private var i = 0

  private fun draw() = drawAt(i++)

  override fun nextInt(bound: Int): Int = minOf((draw() * bound).toInt(), bound - 1)

  override fun nextDouble(): Double = draw()

  override fun next(bits: Int): Int = (draw() * (1L shl bits)).toLong().toInt()
}
