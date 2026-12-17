package com.ballbattle.game

import kotlin.math.*
import kotlin.random.Random

/**
 * 纯逻辑游戏引擎：不依赖任何 Android UI，便于独立验证。
 * 所有实体均以世界坐标表示，渲染层负责坐标变换。
 */
class GameEngine {

    val players = mutableListOf<Player>()
    val pellets = mutableListOf<Pellet>()
    val viruses = mutableListOf<Virus>()
    val ejects = mutableListOf<EjectedMass>()

    var me: Player = Player(0, "你", Cfg.PLAYER_COLORS[0], false)
        private set

    var gameOver = false
        private set

    var timeMs = 0L
        private set

    private val respawnAt = HashMap<Int, Long>()
    private var nextId = 1

    init {
        reset()
    }

    /** 联机模式下把“自己”指向服务器分配的玩家对象 */
    fun bindMe(player: Player) {
        me = player
    }

    /** 联机快照时间对齐服务器 */
    fun setNetworkTime(ms: Long) {
        timeMs = ms
    }

    fun reset() {
        players.clear()
        pellets.clear()
        viruses.clear()
        ejects.clear()
        respawnAt.clear()
        timeMs = 0L
        gameOver = false
        nextId = 1

        me = Player(0, "你", Cfg.PLAYER_COLORS[0], false)
        me.cells.add(newCell(Cfg.WORLD / 2f, Cfg.WORLD / 2f, Cfg.START_MASS, me))
        players.add(me)

        val names = arrayOf(
            "小蓝", "大火", "绿巨人", "紫龙", "橙子", "闪电", "粉红豹",
            "深海", "柠檬", "大地", "岩浆"
        )
        for (i in 0 until Cfg.BOTS) {
            val p = Player(nextId++, names[i % names.size], Cfg.PLAYER_COLORS[(i + 1) % Cfg.PLAYER_COLORS.size], true)
            var x: Float
            var y: Float
            var guard = 0
            do {
                x = Random.nextFloat() * Cfg.WORLD
                y = Random.nextFloat() * Cfg.WORLD
                guard++
            } while (hypot(x - Cfg.WORLD / 2f, y - Cfg.WORLD / 2f) < 520f && guard < 50)
            val m = Cfg.START_MASS + Random.nextFloat() * 120f
            p.cells.add(newCell(x, y, m, p))
            players.add(p)
        }

        repeat(Cfg.PELLETS) { pellets.add(randomPellet()) }
        repeat(Cfg.VIRUSES) { viruses.add(randomVirus()) }
    }

    private fun newCell(x: Float, y: Float, mass: Float, owner: Player, vx: Float = 0f, vy: Float = 0f, mergeDelay: Long = 0L): Cell =
        Cell(x, y, mass, owner.id, owner.color, owner.name,
            mergeAt = timeMs + mergeDelay, vx = vx, vy = vy)

    private fun randomPellet(): Pellet = Pellet(
        Random.nextFloat() * Cfg.WORLD,
        Random.nextFloat() * Cfg.WORLD,
        Cfg.FOOD_COLORS[Random.nextInt(Cfg.FOOD_COLORS.size)]
    )

    private fun randomVirus(): Virus = Virus(
        Random.nextFloat() * Cfg.WORLD,
        Random.nextFloat() * Cfg.WORLD
    )

    private fun clamp(c: Cell) {
        val r = c.radius
        c.x = c.x.coerceIn(r, Cfg.WORLD - r)
        c.y = c.y.coerceIn(r, Cfg.WORLD - r)
    }

    /** 玩家质心 */
    private fun centerOf(cells: List<Cell>): Pair<Float, Float> {
        var m = 0f; var x = 0f; var y = 0f
        for (c in cells) { x += c.x * c.mass; y += c.y * c.mass; m += c.mass }
        return if (m > 0f) Pair(x / m, y / m) else Pair(Cfg.WORLD / 2f, Cfg.WORLD / 2f)
    }

    /** 每个球的实际朝向：跟随玩家方向；停球聚拢时外圈球朝向质心（原版中吐/交叉吐原理） */
    private fun faceOf(c: Cell, p: Player): Pair<Float, Float> {
        val len = hypot(p.dirX, p.dirY)
        if (len >= 0.05f) return Pair(p.dirX / len, p.dirY / len)
        val cc = centerOf(p.cells)
        val gx = cc.first - c.x; val gy = cc.second - c.y
        val gd = hypot(gx, gy)
        return if (gd > 1f) Pair(gx / gd, gy / gd) else Pair(c.fx, c.fy)
    }

    /** 主更新，dt 单位为秒 */
    fun update(dt: Float) {
        if (gameOver) return
        val step = dt.coerceIn(0f, 0.05f)
        timeMs += (step * 1000f).toLong()

        applyActions()

        // 1. 移动 + 冲量衰减 + 质量自然衰减
        val decay = exp(-3.2f * step)
        for (p in players) {
            if (p.cells.isEmpty()) continue
            val raw = hypot(p.dirX, p.dirY)
            val len = if (raw > 1f) raw else 1f       // 保留摇杆力度：轻拉慢、拉满快
            val dx = p.dirX / len
            val dy = p.dirY / len
            val power = minOf(1f, raw)
            // 原版：主球（最大）随摇杆走；其余分身始终缓慢朝主球滑入（不只停球时），
            // 且质量小的球速度更快 → 移动中也会自然追上并融合。合体计时每球独立。
            var main = p.cells[0]
            for (c in p.cells) if (c.mass > main.mass) main = c
            for (c in p.cells) {
                if (c.mergingInto != null) continue   // 融合动画接管位置
                val sp = speedFor(c.mass) * power
                c.x += (dx * sp + c.vx) * step
                c.y += (dy * sp + c.vy) * step
                if (c !== main) {
                    val gx = main.x - c.x
                    val gy = main.y - c.y
                    val gd = hypot(gx, gy)
                    if (gd > 1f) {
                        val massBonus = (main.mass / c.mass).coerceIn(0.6f, 2.2f)
                        val gsp = speedFor(c.mass) * 0.42f * massBonus
                        val gs = minOf(gsp, gd * 2.6f)
                        c.x += gx / gd * gs * step
                        c.y += gy / gd * gs * step
                    }
                }
                // 更新每个球的实际朝向（供吐球/分身使用）
                val f = faceOf(c, p)
                c.fx = f.first; c.fy = f.second
                c.vx *= decay
                c.vy *= decay
                if (c.mass > Cfg.DECAY_START) c.mass -= c.mass * 0.0016f * step
                clamp(c)
            }
        }

        // 原版：分身是有体积的实体，冷却期内不能互相重叠——互相推开保持贴合。
        // 冷却结束后排斥解除，滑入力才能让小球穿入大球触发融合动画。融合中的球跳过。
        for (p in players) {
            val cs = p.cells
            for (i in cs.indices) {
                for (j in i + 1 until cs.size) {
                    val a = cs[i]
                    val b = cs[j]
                    if (a.mergingInto != null || b.mergingInto != null) continue
                    if (timeMs >= a.mergeAt && timeMs >= b.mergeAt) continue
                    var dx = b.x - a.x
                    var dy = b.y - a.y
                    var d = hypot(dx, dy)
                    if (d < 0.01f) { dx = 1f; dy = 0f; d = 0.01f }
                    val minD = (a.radius + b.radius) * 0.92f
                    if (d < minD) {
                        val push = (minD - d) * 0.5f
                        val ux = dx / d
                        val uy = dy / d
                        a.x -= ux * push; a.y -= uy * push
                        b.x += ux * push; b.y += uy * push
                        clamp(a); clamp(b)
                    }
                }
            }
        }

        // 2. 孢子/吐出物运动
        val eit = ejects.iterator()
        while (eit.hasNext()) {
            val e = eit.next()
            e.x += e.vx * step
            e.y += e.vy * step
            e.vx *= decay
            e.vy *= decay
            if (e.x < 0f || e.y < 0f || e.x > Cfg.WORLD || e.y > Cfg.WORLD) eit.remove()
        }

        val all = ArrayList<Cell>()
        for (p in players) all.addAll(p.cells)
        val ownerOf = HashMap<Int, Player>()
        for (p in players) ownerOf[p.id] = p
        val eaten = HashSet<Cell>()

        // 3. 吃食物
        for (c in all) {
            if (c in eaten || c.mergingInto != null) continue
            for (i in pellets.indices) {
                val f = pellets[i]
                if (abs(f.x - c.x) > c.radius || abs(f.y - c.y) > c.radius) continue
                if (hypot(f.x - c.x, f.y - c.y) < c.radius - 3f) {
                    c.mass += Cfg.PELLET_MASS
                    ownerOf[c.ownerId]?.let { it.score += Cfg.PELLET_MASS }
                    pellets[i] = randomPellet()
                }
            }
        }

        // 4. 吃吐出物
        val eit2 = ejects.iterator()
        while (eit2.hasNext()) {
            val e = eit2.next()
            var consumed = false
            for (c in all) {
                if (c in eaten || c.mergingInto != null) continue
                if (e.ownerId == c.ownerId && timeMs - e.createdAt < Cfg.EJECT_LOCK) continue
                if (c.mass < e.mass * Cfg.EAT_RATIO) continue
                // 孢子是可吃回的实体；按孢子半径判定，而非 e.mass*2（对小球恒为负，永远吃不到）
                if (hypot(e.x - c.x, e.y - c.y) < c.radius - massToRadius(e.mass) * 0.4f) {
                    c.mass += e.mass
                    ownerOf[c.ownerId]?.let { it.score += e.mass }
                    consumed = true
                    break
                }
            }
            if (consumed) eit2.remove()
        }

        // 5. 球吃球
        for (a in all) {
            if (a in eaten || a.mergingInto != null) continue
            for (b in all) {
                if (a === b || b in eaten || b.mergingInto != null || a.ownerId == b.ownerId) continue
                if (a.mass <= b.mass * Cfg.EAT_RATIO) continue
                val d = hypot(a.x - b.x, a.y - b.y)
                if (d < a.radius - b.radius * 0.55f) {
                    a.mass += b.mass
                    ownerOf[a.ownerId]?.let { it.score += b.mass }
                    eaten.add(b)
                }
            }
        }

        // 6. 刺球交互：够大的球扎刺 = 增重 + 爆出分身（原版是发育神器），小球安全穿过
        for (v in viruses) {
            val vr = massToRadius(Cfg.VIRUS_MASS)
            for (c in all) {
                if (c in eaten || c.mergingInto != null) continue
                val d = hypot(c.x - v.x, c.y - v.y)
                if (d > c.radius + vr * 0.75f) continue
                if (c.mass >= Cfg.VIRUS_MASS * 0.8f) {
                    val owner = ownerOf[c.ownerId] ?: me
                    c.mass += Cfg.VIRUS_MASS * 0.45f
                    owner.score += Cfg.VIRUS_MASS * 0.45f
                    forceBurst(c, owner)
                    val np = randomVirus()
                    v.x = np.x; v.y = np.y
                }
                break
            }
        }

        // 7. 同步移除被吃的球
        for (p in players) p.cells.removeAll(eaten)

        // 8. 自己细胞合并
        mergeOwnCells(step)

        // 9. AI 决策
        for (p in players) if (p.isBot && timeMs >= p.botThinkAt) botThink(p)

        // 10. 死亡 / 复活
        for (p in players) {
            if (p.cells.isEmpty()) {
                if (!p.isBot) {
                    gameOver = true
                } else if (!respawnAt.containsKey(p.id)) {
                    p.score = 0f
                    respawnAt[p.id] = timeMs + 3000L
                }
            }
        }
        val rit = respawnAt.entries.iterator()
        while (rit.hasNext()) {
            val e = rit.next()
            if (timeMs >= e.value) {
                val p = players.find { it.id == e.key }
                if (p != null) {
                    p.cells.add(newCell(Random.nextFloat() * Cfg.WORLD, Random.nextFloat() * Cfg.WORLD, Cfg.START_MASS, p))
                }
                rit.remove()
            }
        }
    }

    private fun applyActions() {
        for (p in players) {
            if (p.wantSplit) { split(p); p.wantSplit = false }
            // 原版：长按连续发射孢子，有固定间隔
            val due = p.wantEject || (p.ejectHeld && timeMs - p.lastEjectAt >= Cfg.EJECT_INTERVAL)
            if (due) {
                eject(p)
                p.lastEjectAt = timeMs
                p.wantEject = false
            }
        }
    }

    fun split(p: Player) {
        val snapshot = p.cells.toList()
        for (c in snapshot) {
            if (p.cells.size >= Cfg.MAX_CELLS) break
            if (c.mass < Cfg.MIN_SPLIT) continue
            val half = c.mass / 2f
            c.mass = half
            val f = faceOf(c, p)
            val dx = f.first
            val dy = f.second
            val offset = c.radius * 0.7f
            val nc = newCell(
                c.x + dx * offset, c.y + dy * offset, half, p,
                vx = dx * Cfg.SPLIT_SPEED, vy = dy * Cfg.SPLIT_SPEED,
                mergeDelay = Cfg.MERGE_DELAY
            )
            nc.fx = dx; nc.fy = dy
            c.mergeAt = timeMs + Cfg.MERGE_DELAY
            p.cells.add(nc)
        }
    }

    fun eject(p: Player) {
        for (c in p.cells) {
            if (c.mass < Cfg.EJECT_MIN_MASS) continue
            val f = faceOf(c, p)
            val dx = f.first
            val dy = f.second
            c.mass -= Cfg.EJECT_LOSS
            ejects.add(EjectedMass(
                c.x + dx * (c.radius + 6f), c.y + dy * (c.radius + 6f),
                dx * Cfg.EJECT_SPEED, dy * Cfg.EJECT_SPEED,
                p.color, p.id, timeMs
            ))
        }
    }

    private fun forceBurst(c: Cell, owner: Player) {
        val room = Cfg.MAX_CELLS - owner.cells.size + 1
        val n = minOf(5, maxOf(1, room))
        if (n <= 1) return
        val share = c.mass / n
        c.mass = share
        // 爆出的分身沿玩家当前朝向呈扇形射出（原版手感），不再完全随机乱飞
        var dx = owner.dirX
        var dy = owner.dirY
        val len = hypot(dx, dy)
        if (len < 0.05f) { dx = 1f; dy = 0f } else { dx /= len; dy /= len }
        val baseAng = atan2(dy, dx)
        for (i in 1 until n) {
            val ang: Float = (baseAng + (PI * 2.0 * i / n) * 0.55 - (PI * (n - 2)) * 0.275).toFloat()
            owner.cells.add(newCell(
                c.x + cos(ang) * c.radius * 0.8f, c.y + sin(ang) * c.radius * 0.8f, share, owner,
                vx = cos(ang) * Cfg.SPLIT_SPEED * 0.85f,
                vy = sin(ang) * Cfg.SPLIT_SPEED * 0.85f,
                mergeDelay = Cfg.MERGE_DELAY
            ))
        }
        c.vx = dx * Cfg.SPLIT_SPEED * 0.85f
        c.vy = dy * Cfg.SPLIT_SPEED * 0.85f
        c.mergeAt = timeMs + Cfg.MERGE_DELAY
    }

    private fun mergeOwnCells(dt: Float) {
        // 原版：小球中心进入大球→启动滑入融合动画→逐渐缩小并入大球，不是瞬间消失
        for (p in players) {
            if (p.cells.size < 2) continue
            for (small in p.cells) {
                if (small.mergingInto != null || timeMs < small.mergeAt) continue
                for (big in p.cells) {
                    if (big === small || big.mergingInto != null || big.mass < small.mass * 0.98f) continue
                    val d = hypot(small.x - big.x, small.y - big.y)
                    if (d < big.radius * 0.82f) {
                        small.mergingInto = big
                        small.mergeFromX = small.x
                        small.mergeFromY = small.y
                        small.mergeStartMass = small.mass
                        small.mergeT = 0f
                        break
                    }
                }
            }
        }
        // 推进融合动画：滑向大球中心 + 质量渐次转移，约 MERGE_ANIM_SEC 秒完成
        for (p in players) {
            for (i in p.cells.indices.reversed()) {
                val s = p.cells[i]
                val big = s.mergingInto ?: continue
                s.mergeT += dt / Cfg.MERGE_ANIM_SEC
                val t = s.mergeT.coerceIn(0f, 1f)
                val e = t * t * (3f - 2f * t)   // smoothstep
                s.x = s.mergeFromX + (big.x - s.mergeFromX) * e
                s.y = s.mergeFromY + (big.y - s.mergeFromY) * e
                val newMass = s.mergeStartMass * (1f - e)
                big.mass += (s.mass - newMass)
                s.mass = newMass
                if (t >= 1f) {
                    big.mass += s.mass
                    p.cells.removeAt(i)
                }
            }
        }
    }

    private fun botThink(p: Player) {
        p.botThinkAt = timeMs + (120L..260L).random()
        val main = p.cells.maxByOrNull { it.mass } ?: return
        val cx = centerX(p.cells)
        val cy = centerY(p.cells)

        var threatX = 0f; var threatY = 0f; var threatW = 0f
        var preyX = 0f; var preyY = 0f; var preyW = 0f

        for (q in players) {
            if (q.id == p.id) continue
            for (c in q.cells) {
                val dx = c.x - cx
                val dy = c.y - cy
                val d = hypot(dx, dy)
                if (d > 900f || d < 0.01f) continue
                val w = 1000f / d
                if (c.mass > main.mass * Cfg.EAT_RATIO) {
                    threatX -= dx / d * w; threatY -= dy / d * w; threatW += w
                } else if (main.mass > c.mass * Cfg.EAT_RATIO * 1.15f) {
                    preyX += dx / d * w; preyY += dy / d * w; preyW += w
                }
            }
        }

        val sampleStep = maxOf(1, Cfg.PELLETS / 90)
        for (i in 0 until Cfg.PELLETS step sampleStep) {
            val f = pellets[i]
            val dx = f.x - cx
            val dy = f.y - cy
            val d = hypot(dx, dy)
            if (d in 1f..700f) {
                val w = 220f / d
                preyX += dx / d * w; preyY += dy / d * w; preyW += w
            }
        }

        if (threatW > preyW * 1.2f && threatW > 0f) {
            p.dirX = threatX; p.dirY = threatY
        } else if (preyW > 0f) {
            p.dirX = preyX; p.dirY = preyY
            if (main.mass > 180f && preyW > 6f && Random.nextFloat() < 0.04f) p.wantSplit = true
        } else {
            val ang = atan2(cy - Cfg.WORLD / 2f, cx - Cfg.WORLD / 2f) + (Random.nextFloat() - 0.5f)
            p.dirX = cos(ang); p.dirY = sin(ang)
        }
        if (Random.nextFloat() < 0.004f) p.wantEject = true
    }

    fun leaderboard(): List<Player> = players.sortedByDescending { totalMass(it.cells) }.take(5)

    fun rankOf(p: Player): Int = players.sortedByDescending { totalMass(it.cells) }.indexOf(p) + 1
}
