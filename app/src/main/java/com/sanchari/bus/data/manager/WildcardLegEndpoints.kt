package com.sanchari.bus.data.manager

internal object WildcardLegEndpoints {
    // Places are consecutive-name-collapsed visits in route order, not clock order.
    fun find(places: List<String>, incoming: Boolean): IntArray {
        val ordered = if (incoming) places.asReversed() else places
        val endpoints = IntArray(places.size)
        val seen = HashSet<String>()
        var end = 0
        for (start in ordered.indices) {
            while (end < ordered.size && seen.add(ordered[end])) end++
            val originalStart = if (incoming) places.lastIndex - start else start
            endpoints[originalStart] = if (incoming) places.size - end else end - 1
            seen.remove(ordered[start])
        }
        return endpoints
    }
}
