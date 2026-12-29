package dev.zeroinput.ime.core

import dev.zeroinput.engine.api.Candidate
import dev.zeroinput.engine.api.EngineSnapshot
import dev.zeroinput.engine.api.EngineUpdate
import dev.zeroinput.engine.api.InputEngine
import dev.zeroinput.engine.api.PageDirection
import java.util.TreeMap

/** Bounded browsing history; selection restores and verifies the engine's original page. */
internal class CandidateWindow {
    data class Route(val page: Int, val index: Int, val original: Candidate) {
        // A page-local ID can be reused for the same text with another reading.
        // Ranking scores and display notes do not affect what selection consumes.
        fun matches(candidate: Candidate?): Boolean =
            candidate != null && candidate.id == original.id && candidate.text == original.text &&
                candidate.input == original.input && candidate.kind == original.kind &&
                candidate.dictionaryReading == original.dictionaryReading &&
                candidate.pinyinMatch == original.pinyinMatch
    }
    private val pages = TreeMap<Int, EngineSnapshot>()
    private var cursor = 0
    private var routes = emptyMap<String, Route>()
    val isBrowsing: Boolean get() = pages.isNotEmpty()

    fun clear() { pages.clear(); routes = emptyMap(); cursor = 0 }

    fun changePage(engine: InputEngine, current: EngineSnapshot, direction: PageDirection): EngineUpdate {
        val forward = direction == PageDirection.NEXT
        val edge = if (forward) pages.lastEntry() else pages.firstEntry()
        val boundary = edge?.value ?: current
        val allowed = if (forward) boundary.hasNextPage else boundary.hasPreviousPage
        if (!allowed) return EngineUpdate(current, consumed = false)
        val origin = cursor
        val target = (edge?.key ?: origin) + if (forward) 1 else -1
        val update = moveTo(engine, target, current)
        if (update.committedText.isNotEmpty() || update.snapshot.rawInput != current.rawInput) {
            clear()
        } else if (cursor == target) {
            // A deferred first request is still the original page, with its original highlight.
            if (pages.isEmpty()) pages[origin] = current
            pages[target] = update.snapshot
            while (pages.size > MAX_PAGES) {
                if (forward) pages.pollFirstEntry() else pages.pollLastEntry()
            }
        } else if (pages.containsKey(cursor)) {
            // A declined move can still withdraw an exhausted edge.
            pages[cursor] = update.snapshot
        }
        return update
    }

    fun snapshot(current: EngineSnapshot): EngineSnapshot {
        if (pages.isEmpty()) {
            routes = current.candidates.mapIndexed { index, candidate ->
                candidate.id to Route(cursor, index, candidate)
            }.toMap()
            return current
        }
        val visible = ArrayList<Candidate>()
        val updatedRoutes = LinkedHashMap<String, Route>()
        for ((page, snapshot) in pages) for ((index, candidate) in snapshot.candidates.withIndex()) {
            // Preserve initial-page identities when browsing appends rows.
            val id = if (page == 0) candidate.id else "page:$page:$index:${candidate.id}"
            visible += candidate.copy(id = id)
            updatedRoutes[id] = Route(page, index, candidate)
        }
        routes = updatedRoutes
        return current.copy(candidates = visible, highlightedIndex = 0,
            hasPreviousPage = pages.firstEntry()?.value?.hasPreviousPage == true,
            hasNextPage = pages.lastEntry()?.value?.hasNextPage == true)
    }

    fun route(id: String): Route? = routes[id]

    fun select(engine: InputEngine, route: Route, current: EngineSnapshot, beforeSymbol: Boolean = false): EngineUpdate {
        val moved = moveTo(engine, route.page, current)
        // Restoring a visible choice can pause on an intermediate page. Keep the window
        // only if the engine is still on that exact page. A fresh action retries the route.
        if (cursor != route.page && !moved.consumed && moved.committedText.isEmpty() &&
            route.page in pages && moved.snapshot == pages[cursor]) return moved
        val candidate = moved.snapshot.candidates.getOrNull(route.index)
        if (cursor != route.page || moved.snapshot.rawInput != current.rawInput || !route.matches(candidate)) {
            clear()
            return moved.copy(consumed = false)
        }
        clear()
        return if (beforeSymbol) engine.selectCandidateBeforeSymbol(route.index) else engine.selectCandidate(route.index)
    }

    private fun moveTo(engine: InputEngine, target: Int, current: EngineSnapshot): EngineUpdate {
        var update = EngineUpdate(current, consumed = false)
        if (kotlin.math.abs(target - cursor) > MAX_PAGES) return update
        while (cursor != target) {
            val direction = if (target > cursor) PageDirection.NEXT else PageDirection.PREVIOUS
            update = engine.changePage(direction)
            if (update.committedText.isNotEmpty() || update.snapshot.rawInput != current.rawInput) return update
            // A deferred request can return the last native page's separator formatting too.
            if (update.snapshot.composition != current.composition) {
                update = update.copy(snapshot = update.snapshot.copy(composition = current.composition))
            }
            if (!update.consumed) return update
            cursor += if (direction == PageDirection.NEXT) 1 else -1
        }
        return update
    }

    companion object { const val MAX_PAGES = 6 }
}
