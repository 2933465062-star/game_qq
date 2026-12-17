package com.ballbattle.game

import kotlin.math.abs

fun main() {
    val e = GameEngine()
    e.reset()
    // 关闭 AI 干扰，只留玩家
    for (p in e.players) if (p !== e.me) p.cells.clear()

    val a = e.me.cells[0]
    a.mass = 80f
    a.mergeAt = -9999L
    e.me.dirX = 0f; e.me.dirY = 0f
    val b = Cell(a.x + 90f, a.y, 80f, e.me.id, e.me.color, e.me.name, mergeAt = -9999L)
    e.me.cells.add(b)

    val startMass = totalMass(e.me.cells)
    check(abs(startMass - 160f) < 0.01f) { "初始质量错误: $startMass" }

    var sawMerging = false
    var framesToMerge = -1
    val dt = 1f / 60f
    for (i in 0..120) {
        e.update(dt)
        if (e.me.cells.any { it.mergingInto != null }) sawMerging = true
        val m = totalMass(e.me.cells)
        check(abs(m - 160f) < 0.5f) { "质量不守恒 frame=$i mass=$m" }
        if (e.me.cells.size == 1) { framesToMerge = i; break }
    }
    check(sawMerging) { "未进入融合动画状态" }
    check(framesToMerge > 0) { "未完成合体" }
    val durMs = framesToMerge * dt * 1000
    println("MERGE ANIM OK | 触发融合动画=true | 合体耗时=${durMs.toInt()}ms | 质量守恒=160 | 最终球数=${e.me.cells.size}")
}
