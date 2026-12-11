package com.hoiekim.turnip.foundation

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Core Graphics' value types, kept by name so code ported from the iOS app reads the same: a crop rect, a
 * render size and an export transform are the same arithmetic on both platforms. Every coordinate is a
 * [Double] ([CGFloat] on a 64-bit iPhone), y grows downward as in UIKit, and rotations are in radians.
 */
typealias CGFloat = Double

/** Seconds, as Foundation's `TimeInterval`. */
typealias TimeInterval = Double

data class CGPoint(val x: CGFloat, val y: CGFloat) {
    fun applying(t: CGAffineTransform): CGPoint = CGPoint(t.a * x + t.c * y + t.tx, t.b * x + t.d * y + t.ty)

    operator fun plus(other: CGPoint) = CGPoint(x + other.x, y + other.y)

    operator fun minus(other: CGPoint) = CGPoint(x - other.x, y - other.y)

    fun distance(to: CGPoint): CGFloat = hypot(x - to.x, y - to.y)

    companion object {
        val zero = CGPoint(0.0, 0.0)
    }
}

data class CGSize(val width: CGFloat, val height: CGFloat) {
    /** The size after `t`'s linear part: Core Graphics' `CGSize.applying`, signs kept. */
    fun applying(t: CGAffineTransform): CGSize = CGSize(t.a * width + t.c * height, t.b * width + t.d * height)

    val isEmpty: Boolean get() = width <= 0 || height <= 0

    companion object {
        val zero = CGSize(0.0, 0.0)
    }
}

/**
 * Core Graphics' `CGRect`: an origin and a size, standardized on read the way Core Graphics' accessors are,
 * so a negative width reads as the same rect drawn the other way. [CGRect.nullRect] is the empty-union identity.
 */
data class CGRect(val origin: CGPoint, val size: CGSize) {
    constructor(x: CGFloat, y: CGFloat, width: CGFloat, height: CGFloat) : this(CGPoint(x, y), CGSize(width, height))

    val width: CGFloat get() = abs(size.width)
    val height: CGFloat get() = abs(size.height)
    val minX: CGFloat get() = min(origin.x, origin.x + size.width)
    val maxX: CGFloat get() = max(origin.x, origin.x + size.width)
    val minY: CGFloat get() = min(origin.y, origin.y + size.height)
    val maxY: CGFloat get() = max(origin.y, origin.y + size.height)
    val midX: CGFloat get() = (minX + maxX) / 2
    val midY: CGFloat get() = (minY + maxY) / 2
    val center: CGPoint get() = CGPoint(midX, midY)

    val isNull: Boolean get() = origin.x.isInfinite() || origin.y.isInfinite()
    val isEmpty: Boolean get() = isNull || size.width == 0.0 || size.height == 0.0
    val isInfinite: Boolean get() = this == infinite

    val standardized: CGRect get() = if (isNull) this else CGRect(minX, minY, width, height)

    fun insetBy(dx: CGFloat, dy: CGFloat): CGRect {
        if (isNull) return this
        val w = width - 2 * dx
        val h = height - 2 * dy
        return if (w < 0 || h < 0) nullRect else CGRect(minX + dx, minY + dy, w, h)
    }

    fun offsetBy(dx: CGFloat, dy: CGFloat): CGRect = if (isNull) this else CGRect(minX + dx, minY + dy, width, height)

    fun union(other: CGRect): CGRect {
        if (isNull) return other
        if (other.isNull) return this
        val x0 = min(minX, other.minX)
        val y0 = min(minY, other.minY)
        return CGRect(x0, y0, max(maxX, other.maxX) - x0, max(maxY, other.maxY) - y0)
    }

    fun intersection(other: CGRect): CGRect {
        if (isNull || other.isNull) return nullRect
        val x0 = max(minX, other.minX)
        val y0 = max(minY, other.minY)
        val x1 = min(maxX, other.maxX)
        val y1 = min(maxY, other.maxY)
        return if (x1 < x0 || y1 < y0) nullRect else CGRect(x0, y0, x1 - x0, y1 - y0)
    }

    fun intersects(other: CGRect): Boolean {
        val i = intersection(other)
        return !i.isNull && i.width > 0 && i.height > 0
    }

    /** Core Graphics' point containment: the min edges are inside, the max edges outside. */
    fun contains(point: CGPoint): Boolean =
        !isNull && point.x >= minX && point.x < maxX && point.y >= minY && point.y < maxY

    fun contains(rect: CGRect): Boolean =
        !isNull && !rect.isNull && rect.minX >= minX && rect.maxX <= maxX && rect.minY >= minY && rect.maxY <= maxY

    /** The bounding box of the four corners after `t`, as Core Graphics' `CGRect.applying`. */
    fun applying(t: CGAffineTransform): CGRect {
        if (isNull) return this
        val corners = listOf(
            CGPoint(minX, minY).applying(t),
            CGPoint(maxX, minY).applying(t),
            CGPoint(minX, maxY).applying(t),
            CGPoint(maxX, maxY).applying(t),
        )
        val x0 = corners.minOf { it.x }
        val y0 = corners.minOf { it.y }
        return CGRect(x0, y0, corners.maxOf { it.x } - x0, corners.maxOf { it.y } - y0)
    }

    val integral: CGRect
        get() {
            if (isNull) return this
            val x0 = kotlin.math.floor(minX)
            val y0 = kotlin.math.floor(minY)
            return CGRect(x0, y0, kotlin.math.ceil(maxX) - x0, kotlin.math.ceil(maxY) - y0)
        }

    companion object {
        val zero = CGRect(0.0, 0.0, 0.0, 0.0)
        /** Core Graphics' `CGRect.null`: the identity of [union], and what an empty [intersection] returns. */
        val nullRect = CGRect(Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, 0.0, 0.0)
        val infinite = CGRect(-Double.MAX_VALUE / 2, -Double.MAX_VALUE / 2, Double.MAX_VALUE, Double.MAX_VALUE)
    }
}

/**
 * Core Graphics' affine transform, `[a b 0; c d 0; tx ty 1]` acting on row vectors: a point maps to
 * `(a·x + c·y + tx, b·x + d·y + ty)`. [concatenating] applies `this` first, then `other`, exactly as on iOS,
 * so an export or preview transform built step by step composes in the same order.
 */
data class CGAffineTransform(
    val a: CGFloat,
    val b: CGFloat,
    val c: CGFloat,
    val d: CGFloat,
    val tx: CGFloat,
    val ty: CGFloat,
) {
    val isIdentity: Boolean get() = this == identity

    fun concatenating(other: CGAffineTransform): CGAffineTransform = CGAffineTransform(
        a = a * other.a + b * other.c,
        b = a * other.b + b * other.d,
        c = c * other.a + d * other.c,
        d = c * other.b + d * other.d,
        tx = tx * other.a + ty * other.c + other.tx,
        ty = tx * other.b + ty * other.d + other.ty,
    )

    fun translatedBy(x: CGFloat, y: CGFloat): CGAffineTransform = translation(x, y).concatenating(this)

    fun scaledBy(x: CGFloat, y: CGFloat): CGAffineTransform = scale(x, y).concatenating(this)

    fun rotated(by: CGFloat): CGAffineTransform = rotation(by).concatenating(this)

    fun inverted(): CGAffineTransform {
        val det = a * d - b * c
        if (det == 0.0) return this
        return CGAffineTransform(
            a = d / det,
            b = -b / det,
            c = -c / det,
            d = a / det,
            tx = (c * ty - d * tx) / det,
            ty = (b * tx - a * ty) / det,
        )
    }

    /** The rotation part, in radians: `atan2(b, a)`. */
    val rotationAngle: CGFloat get() = atan2(b, a)

    /** The nine values `android.graphics.Matrix.setValues` takes, which maps points the same way. */
    fun toValues(): FloatArray =
        floatArrayOf(a.toFloat(), c.toFloat(), tx.toFloat(), b.toFloat(), d.toFloat(), ty.toFloat(), 0f, 0f, 1f)

    companion object {
        val identity = CGAffineTransform(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)

        fun translation(x: CGFloat, y: CGFloat) = CGAffineTransform(1.0, 0.0, 0.0, 1.0, x, y)

        fun scale(x: CGFloat, y: CGFloat) = CGAffineTransform(x, 0.0, 0.0, y, 0.0, 0.0)

        fun rotation(angle: CGFloat): CGAffineTransform {
            val c = cos(angle)
            val s = sin(angle)
            return CGAffineTransform(c, s, -s, c, 0.0, 0.0)
        }
    }
}
