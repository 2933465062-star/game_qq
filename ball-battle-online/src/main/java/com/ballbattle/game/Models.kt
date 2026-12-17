package com.ballbattle.game

import android.graphics.Color
import kotlin.math.sqrt

/** 全局玩法参数：数值来自经典 agar/球球大作战手感调校 */
object Cfg {
    const val WORLD = 3200f
    const val PELLETS = 720
    const val VIRUSES = 20
    const val BOTS = 11

    const val START_MASS = 42f
    const val PELLET_MASS = 1f
    const val VIRUS_MASS = 68f
    const val VIRUS_REWARD = 38f

    // 原版口径（B站WIKI「按键」）：质量>=32 可吐孢子，消耗14；质量>=36 可分身
    const val EJECT_MASS = 14f
    const val EJECT_LOSS = 14f
    const val EJECT_MIN_MASS = 32f
    const val EJECT_SPEED = 520f
    const val EJECT_LOCK = 250L
    const val EJECT_INTERVAL = 110L   // 长按连续吐孢子的间隔

    const val MIN_SPLIT = 36f
    const val MAX_CELLS = 16
    const val SPLIT_SPEED = 640f
    const val MERGE_DELAY = 4000L
    const val MERGE_ANIM_SEC = 0.55f

    const val EAT_RATIO = 1.12f
    const val DECAY_START = 220f

    val PLAYER_COLORS = intArrayOf(
        Color.rgb(46, 124, 246), Color.rgb(239, 83, 80), Color.rgb(76, 175, 80),
        Color.rgb(156, 39, 176), Color.rgb(255, 152, 0), Color.rgb(0, 188, 212),
        Color.rgb(233, 30, 99), Color.rgb(63, 81, 181), Color.rgb(205, 220, 57),
        Color.rgb(121, 85, 72), Color.rgb(0, 150, 136), Color.rgb(255, 112, 67)
    )
    val FOOD_COLORS = intArrayOf(
        Color.rgb(255, 183, 77), Color.rgb(129, 212, 250), Color.rgb(206, 147, 216),
        Color.rgb(174, 213, 129), Color.rgb(255, 138, 128), Color.rgb(144, 202, 249)
    )
}

fun massToRadius(m: Float): Float = (sqrt(m) * 4f).coerceAtLeast(7f)
fun speedFor(m: Float): Float = (215f / (1f + m * 0.001f)).coerceIn(72f, 240f)

class Cell(
    var x: Float,
    var y: Float,
    var mass: Float,
    val ownerId: Int,
    val color: Int,
    val name: String,
    var mergeAt: Long = 0L,
    var vx: Float = 0f,
    var vy: Float = 0f,
    var fx: Float = 1f,     // 每个球自己的朝向：吐球/分身沿此方向（中吐/交叉吐基础）
    var fy: Float = 0f,
    // 融合动画：小球进入大球后滑入、渐缩、质量渐次转移，而非瞬间消失
    var mergingInto: Cell? = null,
    var mergeFromX: Float = 0f,
    var mergeFromY: Float = 0f,
    var mergeT: Float = 0f,
    var mergeStartMass: Float = 0f,
    var netFade: Float = 1f      // 联机快照里的融合淡出值，单机恒为 1
) {
    val radius: Float get() = massToRadius(mass)
}

class Player(
    val id: Int,
    val name: String,
    val color: Int,
    val isBot: Boolean
) {
    val cells = mutableListOf<Cell>()
    var dirX = 0f
    var dirY = 0f
    var score = 0f
    var wantSplit = false
    var wantEject = false
    var ejectHeld = false          // 长按连续吐孢子
    var lastEjectAt = 0L
    var botThinkAt = 0L
}

class Pellet(val x: Float, val y: Float, val color: Int, val shape: Int = (Math.random() * 3).toInt())

class Virus(var x: Float, var y: Float)

class EjectedMass(
    var x: Float,
    var y: Float,
    var vx: Float,
    var vy: Float,
    val color: Int,
    val ownerId: Int,
    val createdAt: Long
) {
    val mass: Float = Cfg.EJECT_MASS
}

fun totalMass(cells: List<Cell>): Float {
    var s = 0f
    for (c in cells) s += c.mass
    return s
}

fun centerX(cells: List<Cell>): Float {
    var m = 0f
    var s = 0f
    for (c in cells) { s += c.x * c.mass; m += c.mass }
    return if (m > 0f) s / m else Cfg.WORLD / 2f
}

fun centerY(cells: List<Cell>): Float {
    var m = 0f
    var s = 0f
    for (c in cells) { s += c.y * c.mass; m += c.mass }
    return if (m > 0f) s / m else Cfg.WORLD / 2f
}
