package uk.co.mfrost.scorer.core.model

/**
 * An exact rational number, used for every musical time value (durations and
 * positions within a measure, measured in whole notes). Floating point would
 * accumulate error across tuplets and make "is this measure full?" checks
 * unreliable.
 */
data class Fraction private constructor(val num: Long, val den: Long) : Comparable<Fraction> {

    operator fun plus(o: Fraction) = of(num * o.den + o.num * den, den * o.den)
    operator fun minus(o: Fraction) = of(num * o.den - o.num * den, den * o.den)
    operator fun unaryMinus() = Fraction(-num, den)
    operator fun times(o: Fraction) = of(num * o.num, den * o.den)
    operator fun times(n: Int) = of(num * n, den)
    operator fun div(o: Fraction) = of(num * o.den, den * o.num)
    operator fun div(n: Int) = of(num, den * n)

    override fun compareTo(other: Fraction): Int = (num * other.den).compareTo(other.num * den)

    fun toDouble(): Double = num.toDouble() / den

    val isZero: Boolean get() = num == 0L
    val isPositive: Boolean get() = num > 0L

    override fun toString(): String = if (den == 1L) "$num" else "$num/$den"

    companion object {
        val ZERO = Fraction(0, 1)
        val ONE = Fraction(1, 1)

        fun of(num: Long, den: Long): Fraction {
            require(den != 0L) { "zero denominator" }
            val sign = if (den < 0) -1 else 1
            val g = gcd(kotlin.math.abs(num), kotlin.math.abs(den)).coerceAtLeast(1)
            return Fraction(sign * num / g, sign * den / g)
        }

        fun of(num: Int, den: Int): Fraction = of(num.toLong(), den.toLong())

        tailrec fun gcd(a: Long, b: Long): Long = if (b == 0L) a else gcd(b, a % b)

        fun lcm(a: Long, b: Long): Long = a / gcd(a, b) * b
    }
}

fun Iterable<Fraction>.sum(): Fraction = fold(Fraction.ZERO) { acc, f -> acc + f }

fun minOf(a: Fraction, b: Fraction): Fraction = if (a <= b) a else b
