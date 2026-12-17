package com.ballbattle.game

import kotlin.math.sin
import kotlin.math.cos
import kotlin.random.Random

fun main() {
    val e = GameEngine()
    var frames = 0
    var deaths = 0
    var splits = 0
    var ejects = 0
    val dt = 1f / 60f

    repeat(3000) { i ->
        if (e.gameOver) { e.reset(); deaths++ }
        e.me.dirX = sin(i * 0.013f)
        e.me.dirY = cos(i * 0.011f)
        if (i % 97 == 0) { e.me.wantSplit = true; splits++ }
        if (i % 61 == 0) { e.me.wantEject = true; ejects++ }
        e.update(dt)
        frames++
        check(e.players.isNotEmpty()) { "players empty at frame $i" }
        check(e.pellets.isNotEmpty()) { "pellets empty at frame $i" }
        for (p in e.players) check(p.cells.size <= Cfg.MAX_CELLS) { "cell overflow" }
    }

    val mass = totalMass(e.me.cells)
    val board = e.leaderboard()
    check(board.isNotEmpty()) { "leaderboard empty" }
    println("SMOKE OK | frames=$frames deaths=$deaths splits=$splits ejects=$ejects")
    println("time=${e.timeMs}ms myMass=${mass.toInt()} score=${e.me.score.toInt()} rank=${e.rankOf(e.me)} bots=${e.players.size - 1}")
}
