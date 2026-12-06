package com.shilapi.xcertplay.speed

/**
 * One editable point of the speed compensation curve.
 *
 * The curve describes how much of the stopped-vehicle attenuation is released at a given
 * speed. It is volume-only and monotonic: it never changes the frequency response.
 */
data class SpeedCurvePoint(
    val speedKmh: Double,
    val volumeDb: Double,
) {
    init {
        require(speedKmh.isFinite() && speedKmh in 0.0..MAX_SPEED_KMH)
        require(volumeDb.isFinite() && volumeDb in 0.0..MAX_VOLUME_DB)
    }

    companion object {
        const val MAX_SPEED_KMH = 120.0
        const val MAX_VOLUME_DB = 6.0
    }
}

/**
 * Piecewise linear speed -> volume compensation curve. Speeds below the first point and
 * above the last point are clamped, so the curve can never extrapolate to unbounded gain.
 */
data class SpeedCompensationCurve(val points: List<SpeedCurvePoint>) {
    init {
        require(points.size >= MIN_POINTS) { "SPEED_CURVE_POINTS: ${points.size} < $MIN_POINTS" }
        require(points.first().speedKmh == 0.0) { "SPEED_CURVE_ORIGIN: first point must be 0 km/h" }
        require(points.zipWithNext().all { (lower, upper) -> upper.speedKmh > lower.speedKmh }) {
            "SPEED_CURVE_ORDER: speeds must strictly increase"
        }
    }

    fun volumeDbAt(speedKmh: Double): Double = interpolate(speedKmh) { it.volumeDb }

    val maxVolumeDb: Double get() = points.maxOf(SpeedCurvePoint::volumeDb)

    val isNeutral: Boolean get() = maxVolumeDb <= 0.0

    fun scaledBy(factor: Double): SpeedCompensationCurve = scale(factor)

    /** Drops every legacy EQ component and makes the volume curve monotonic. */
    fun volumeOnly(): SpeedCompensationCurve {
        var previous = 0.0
        return SpeedCompensationCurve(points.mapIndexed { index, point ->
            previous = if (index == 0) 0.0 else maxOf(previous, point.volumeDb)
            SpeedCurvePoint(point.speedKmh, previous)
        })
    }

    /** Re-samples an older curve onto the six points used by the current editor. */
    fun normalizedToDefaultSpeeds(): SpeedCompensationCurve {
        val base = volumeOnly()
        var previous = 0.0
        return SpeedCompensationCurve(DEFAULT_SPEEDS_KMH.map { speed ->
            previous = maxOf(previous, base.volumeDbAt(speed)).coerceIn(0.0, SpeedCurvePoint.MAX_VOLUME_DB)
            SpeedCurvePoint(speed, previous)
        })
    }

    fun withPoint(index: Int, speedKmh: Double, volumeDb: Double): SpeedCompensationCurve {
        require(index in points.indices) { "SPEED_CURVE_INDEX: $index out of range" }
        val minimum = if (index == 0) 0.0 else points[index - 1].volumeDb
        val maximum = if (index == points.lastIndex) SpeedCurvePoint.MAX_VOLUME_DB else points[index + 1].volumeDb
        val updated = points.toMutableList()
        updated[index] = SpeedCurvePoint(
            speedKmh = if (index == 0) 0.0 else speedKmh.coerceIn(0.0, SpeedCurvePoint.MAX_SPEED_KMH),
            volumeDb = volumeDb.coerceIn(minimum, maximum.coerceAtLeast(minimum)),
        )
        // Keep points strictly ordered even when a user drags a speed slider past its neighbour.
        for (position in 1 until updated.size) {
            if (updated[position].speedKmh <= updated[position - 1].speedKmh) {
                val nextSpeed = updated[position - 1].speedKmh + 1.0
                if (nextSpeed > SpeedCurvePoint.MAX_SPEED_KMH) return this
                updated[position] = updated[position].copy(speedKmh = nextSpeed)
            }
        }
        return SpeedCompensationCurve(updated)
    }

    fun withVolume(index: Int, volumeDb: Double): SpeedCompensationCurve =
        withPoint(index, points[index].speedKmh, volumeDb)

    private fun scale(factor: Double): SpeedCompensationCurve {
        require(factor.isFinite() && factor >= 0.0)
        return SpeedCompensationCurve(
            points.map { point ->
                SpeedCurvePoint(
                    speedKmh = point.speedKmh,
                    volumeDb = (point.volumeDb * factor).coerceIn(0.0, SpeedCurvePoint.MAX_VOLUME_DB),
                )
            },
        )
    }

    private inline fun interpolate(speedKmh: Double, value: (SpeedCurvePoint) -> Double): Double {
        if (speedKmh.isNaN()) return 0.0
        val speed = speedKmh.coerceIn(0.0, SpeedCurvePoint.MAX_SPEED_KMH)
        if (speed <= points.first().speedKmh) return value(points.first())
        if (speed >= points.last().speedKmh) return value(points.last())
        for (index in 1 until points.size) {
            val upper = points[index]
            if (speed <= upper.speedKmh) {
                val lower = points[index - 1]
                val span = upper.speedKmh - lower.speedKmh
                val fraction = if (span <= 0.0) 1.0 else (speed - lower.speedKmh) / span
                return value(lower) + (value(upper) - value(lower)) * fraction
            }
        }
        return value(points.last())
    }

    companion object {
        const val MIN_POINTS = 2

        /** Speeds offered by the curve editor. The last point clamps all higher speeds. */
        val DEFAULT_SPEEDS_KMH = listOf(0.0, 30.0, 60.0, 80.0, 100.0, 120.0)

        /** No compensation at all; used by the OFF preset and reset. */
        val NEUTRAL = SpeedCompensationCurve(
            DEFAULT_SPEEDS_KMH.map { speed -> SpeedCurvePoint(speed, volumeDb = 0.0) },
        )

        /**
         * Standard curve: 0 dB of release at rest, rising to 4 dB at 120 km/h. The runtime
         * applies the difference between the curve maximum and this value as attenuation.
         */
        val STANDARD = SpeedCompensationCurve(
            listOf(
                SpeedCurvePoint(0.0, volumeDb = 0.0),
                SpeedCurvePoint(30.0, volumeDb = 0.8),
                SpeedCurvePoint(60.0, volumeDb = 2.0),
                SpeedCurvePoint(80.0, volumeDb = 2.75),
                SpeedCurvePoint(100.0, volumeDb = 3.5),
                SpeedCurvePoint(120.0, volumeDb = 4.0),
            ),
        )
    }
}
