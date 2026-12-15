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
                candidate.pinyinMatch == original.pinyinMatch
    }
    private val pages = TreeMap<Int, EngineSnapshot>()
    private var cursor = 0
    private var routes = emptyMap<String, Route>()
    val isBrowsing: Boolean get() = pages.isNotEmpty()

    fun clear() { pages.clear(); routes = emptyMap(); cursor = 0 }

    fun changePage(engine: InputEngine, current: EngineSnapshot, direction: PageDirection): EngineUpdate {
        if (pages.isEmpty()) pages[cursor] = current
        val edge = (if (direction == PageDirection.NEXT) pages.lastEntry() else pages.firstEntry())
            ?: return EngineUpdate(current, consumed = false)
        val allowed = if (direction == PageDirection.NEXT) edge.value.hasNextPage else edge.value.hasPreviousPage
        if (!allowed) return EngineUpdate(current, consumed = false)
        val target = edge.key + if (direction == PageDirection.NEXT) 1 else -1
        val update = moveTo(engine, target, current)
        if (!update.consumed && pages.containsKey(cursor)) pages[cursor] = update.snapshot
        if (cursor == target && update.snapshot.rawInput == current.rawInput && update.snapshot.composition == current.composition) {
            pages[target] = update.snapshot
            while (pages.size > MAX_PAGES) {
                if (direction == PageDirection.NEXT) pages.pollFirstEntry() else pages.pollLastEntry()
            }
        } else if (update.snapshot.rawInput != current.rawInput || update.snapshot.composition != current.composition) clear()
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
            if (!update.consumed || update.committedText.isNotEmpty()) return update
            cursor += if (direction == PageDirection.NEXT) 1 else -1
            // Some engines reformat preedit separators for the newly highlighted
            // candidate. Browsing is not an edit: retain the composing presentation
            // or the window/UI will treat every such page as a new input and reset.
            if (update.snapshot.rawInput == current.rawInput) {
                update = update.copy(snapshot = update.snapshot.copy(composition = current.composition))
            } else return update
        }
        return update
    }

    companion object { const val MAX_PAGES = 6 }
}
