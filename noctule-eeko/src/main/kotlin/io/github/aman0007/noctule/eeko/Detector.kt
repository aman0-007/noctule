package io.github.aman0007.noctule.eeko

/** Turns "the modem's notes are in the air" into the start and end of a sound, and draws its notes. */
class Detector {
    enum class Change { STARTED, ENDED }

    var hearing = false
        private set
    val picture: List<FloatArray> get() = columns.map(Notes::scaled)

    private val columns = ArrayDeque<FloatArray>()
    private var notesFor = 0
    private var quietFor = 0
    private var heardFor = 0

    /** @param notes whether this chunk sounds like the modem. Keys, voices and traffic do not. */
    fun process(rows: FloatArray, notes: Boolean): Change? {
        if (!hearing) {
            notesFor = if (notes) notesFor + 1 else 0
            if (notesFor < START_CHUNKS) return null
            hearing = true
            columns.clear()
            quietFor = 0
            heardFor = 0
            return Change.STARTED
        }
        if (heardFor % CHUNKS_PER_COLUMN == 0) columns.addLast(rows.copyOf())
        else columns.last().let { last -> for (i in rows.indices) last[i] = maxOf(last[i], rows[i]) }
        if (columns.size > MAX_COLUMNS) columns.removeFirst()
        heardFor++
        quietFor = if (notes) 0 else quietFor + 1
        if (quietFor < END_CHUNKS) return null
        hearing = false
        notesFor = 0
        return Change.ENDED
    }

    fun takePicture(): List<FloatArray> = picture.also {
        hearing = false
        notesFor = 0
        columns.clear()
    }

    // Chunks last about 20 ms.
    private companion object {
        const val START_CHUNKS = 6
        const val END_CHUNKS = 30
        const val CHUNKS_PER_COLUMN = 6
        const val MAX_COLUMNS = 24
    }
}
