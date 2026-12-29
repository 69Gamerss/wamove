package app.wamove.core

/** Speed over the last ten seconds, so that the time left neither jumps nor lags. */
class SpeedMeter(private val nanoTime: () -> Long = System::nanoTime) {
    private val samples = ArrayDeque<Pair<Long, Long>>()

    fun bytesPerSecond(total: Long): Long {
        val now = nanoTime()
        if (samples.isEmpty() || now - samples.last().first >= 200_000_000 || samples.size == 1) samples += now to total
        while (samples.size > 2 && now - samples.first().first > 10_000_000_000) samples.removeFirst()
        val (since, before) = samples.first()
        val elapsed = now - since
        return if (elapsed < 500_000_000) 0 else ((total - before) / (elapsed / 1e9)).toLong()
    }

    fun reset() = samples.clear()

    companion object {
        /** Null while the speed is unknown. */
        fun secondsLeft(remaining: Long, bytesPerSecond: Long): Long? = if (bytesPerSecond <= 0) null else remaining / bytesPerSecond
    }
}
