package org.pastalab.fray.core.ga.engine

/** NSGA-II's non-dominated sorting and crowding distance, for maximized objectives (§1.4). */
object Pareto {
  /** [a] is at least as good as [b] on every objective and better on one. */
  fun dominates(a: DoubleArray, b: DoubleArray): Boolean {
    var better = false
    for (i in a.indices) {
      if (a[i] < b[i]) return false
      if (a[i] > b[i]) better = true
    }
    return better
  }

  /** Fronts (front 0 is dominated by no one), each point's front, and its crowding distance. */
  class Ranking(val rank: IntArray, val crowding: DoubleArray, val fronts: List<List<Int>>) {
    /** NSGA-II's crowded comparison: the better front wins; on one front, the larger distance. */
    fun better(i: Int, j: Int): Boolean =
        rank[i] < rank[j] || (rank[i] == rank[j] && crowding[i] > crowding[j])
  }

  fun rank(objectives: List<DoubleArray>): Ranking {
    val n = objectives.size
    val dominated = Array(n) { ArrayList<Int>() }
    val count = IntArray(n)
    val rank = IntArray(n)
    val fronts = ArrayList<List<Int>>()
    var front = ArrayList<Int>()
    for (p in 0 until n) {
      for (q in 0 until n) {
        if (p == q) continue
        if (dominates(objectives[p], objectives[q])) dominated[p].add(q)
        else if (dominates(objectives[q], objectives[p])) count[p]++
      }
      if (count[p] == 0) front.add(p)
    }
    var r = 0
    while (front.isNotEmpty()) {
      fronts.add(front)
      val next = ArrayList<Int>()
      for (p in front) {
        rank[p] = r
        for (q in dominated[p]) if (--count[q] == 0) next.add(q)
      }
      front = next
      r++
    }
    val crowding = DoubleArray(n)
    for (f in fronts) crowd(objectives, f, crowding)
    return Ranking(rank, crowding, fronts)
  }

  /** Per objective, the range-normalized gap between each point's neighbors; ends are infinite. */
  private fun crowd(objectives: List<DoubleArray>, front: List<Int>, crowding: DoubleArray) {
    if (front.size <= 2) {
      front.forEach { crowding[it] = Double.POSITIVE_INFINITY }
      return
    }
    val m = objectives[front[0]].size
    for (k in 0 until m) {
      val sorted = front.sortedBy { objectives[it][k] }
      crowding[sorted.first()] = Double.POSITIVE_INFINITY
      crowding[sorted.last()] = Double.POSITIVE_INFINITY
      val range = objectives[sorted.last()][k] - objectives[sorted.first()][k]
      if (range == 0.0) continue
      for (i in 1 until sorted.size - 1) {
        crowding[sorted[i]] += (objectives[sorted[i + 1]][k] - objectives[sorted[i - 1]][k]) / range
      }
    }
  }
}
