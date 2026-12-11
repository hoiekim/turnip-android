package com.hoiekim.turnip.livepose

/**
 * A FIFO with a hard capacity. On overflow it drops its *oldest* element and counts the drop, so a consumer that
 * falls behind loses the stalest work rather than stalling the producer or growing without bound.
 *
 * Sized in the live pose path to a few seconds of samples ([LivePoseSampleChannel.defaultCapacity]); each element
 * there is a ~258 KB tensor, so the bound is a memory safety valve, not steady state. [maxDepth] and [dropCount] are
 * what the acceptance gate reads: a queue that sits near empty means inference is keeping up with capture.
 *
 * No locking of its own so the policy is unit-testable; [LivePoseSampleChannel] adds the lock and the consumer
 * hand-off. Owned by one channel, never shared, so its state is mutated in place (Swift's `mutating` members).
 */
class BoundedSampleQueue<Element>(val capacity: Int) {
    private val elements = ArrayDeque<Element>()

    var dropCount: Int = 0
        private set
    var maxDepth: Int = 0
        private set
    var pushCount: Int = 0
        private set

    init {
        require(capacity > 0) { "BoundedSampleQueue needs room for at least one element (got $capacity)" }
    }

    /**
     * Appends [element], evicting the oldest queued element first when the queue is full. Returns the evicted
     * element so a caller can account for it.
     */
    fun push(element: Element): Element? {
        pushCount += 1
        var dropped: Element? = null
        if (elements.size == capacity) {
            dropped = elements.removeFirst()
            dropCount += 1
        }
        elements.addLast(element)
        maxDepth = maxOf(maxDepth, elements.size)
        return dropped
    }

    fun pop(): Element? = elements.removeFirstOrNull()

    fun removeAll() {
        elements.clear()
    }
}
