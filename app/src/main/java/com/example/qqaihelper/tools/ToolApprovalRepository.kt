package com.example.qqaihelper.tools

import java.time.Instant

/** Explicit human-review boundary for newly imported/generated third-party tools. */
class ToolApprovalRepository(private val tools: ToolRepository) {
    class Review internal constructor(internal val pending: ToolRepository.PendingReview) {
        val tool: ToolRepository.Tool get() = pending.tool
        val source: String get() = pending.source
    }

    fun review(toolId: Long): Review = Review(tools.reviewPending(toolId))

    fun approve(review: Review, approvedBy: String, approvedAt: String = Instant.now().toString()) =
        tools.approvePending(review.pending, approvedBy, approvedAt)

    fun reject(review: Review, rejectedBy: String, rejectedAt: String = Instant.now().toString()) =
        tools.rejectPending(review.pending, rejectedBy, rejectedAt)
}
