package com.ballbattle.game

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.RectF
import android.graphics.Typeface
import android.app.AlertDialog
import android.text.InputType
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.EditText
import org.json.JSONObject
import kotlin.math.*

/** 渲染 + 输入层：SurfaceView 双缓冲，独立游戏线程 */
class GameView(context: Context) : SurfaceView(context), SurfaceHolder.Callback {

    private val engine = GameEngine()
    private var loop: GameLoop? = null

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var viewW = 1
    private var viewH = 1
    private var camX = Cfg.WORLD / 2f
    private var camY = Cfg.WORLD / 2f
    private var zoom = 1f

    // 摇杆状态
    private var joyPointerId = -1
    private var joyBaseX = 0f
    private var joyBaseY = 0f
    private var joyKnobX = 0f
    private var joyKnobY = 0f
    private var joyMoved = false
    private val joyRadius = 130f
    private var ejectPointerId = -1   // 吐球键长按连发

    // 按钮矩形（屏幕坐标）
    private var splitBtn = RectF()
    private var ejectBtn = RectF()
    private var netBtn = RectF()

    // 联机状态：连接后本地 engine 只作为快照容器，不再自行 update
    private var net: NetworkClient? = null
    private var netId = -1
    private var netAlive = true
    private var netStatus = "单机模式"
    private var netLastSend = 0L
    private var netPendingSplit = false
    private var netPendingEject = false
    private var netEjectHeld = false
    private var netDirX = 0f
    private var netDirY = 0f
    private var lastNetUrl = "ws://localhost:8787"
    private val isNet: Boolean get() = net?.connected == true

    init {
        holder.addCallback(this)
        isFocusable = true
        textPaint.typeface = Typeface.DEFAULT_BOLD
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        loop = GameLoop(holder).also { it.start() }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        viewW = width.coerceAtLeast(1)
        viewH = height.coerceAtLeast(1)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        net?.close()
        net = null
        val l = loop ?: return
        l.running = false
        var retry = true
        while (retry) {
            try { l.join(1000); retry = false } catch (_: InterruptedException) {}
        }
        loop = null
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (engine.gameOver) {
            if (!isNet && (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP)) {
                engine.reset()
            }
            return true
        }

        when (action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = event.actionIndex
                val x = event.getX(i)
                val y = event.getY(i)
                when {
                    netBtn.contains(x, y) -> showNetDialog()
                    splitBtn.contains(x, y) -> {
                        if (isNet) netPendingSplit = true else engine.me.wantSplit = true
                    }
                    ejectBtn.contains(x, y) -> {
                        ejectPointerId = event.getPointerId(i)
                        if (isNet) {
                            netPendingEject = true
                            netEjectHeld = true
                        } else {
                            engine.me.wantEject = true
                            engine.me.ejectHeld = true
                        }
                    }
                    joyPointerId == -1 && x < viewW * 0.62f -> {
                        joyPointerId = event.getPointerId(i)
                        joyBaseX = x; joyBaseY = y
                        joyKnobX = x; joyKnobY = y
                        joyMoved = false
                        updateJoy()
                    }
                    else -> {
                        ejectPointerId = event.getPointerId(i)
                        if (isNet) {
                            netPendingEject = true
                            netEjectHeld = true
                        } else {
                            engine.me.wantEject = true
                            engine.me.ejectHeld = true
                        }
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (joyPointerId != -1) {
                    for (i in 0 until event.pointerCount) {
                        if (event.getPointerId(i) == joyPointerId) {
                            joyKnobX = event.getX(i)
                            joyKnobY = event.getY(i)
                            updateJoy()
                            break
                        }
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                val pid = event.getPointerId(event.actionIndex)
                if (pid == ejectPointerId) {
                    ejectPointerId = -1
                    if (isNet) netEjectHeld = false else engine.me.ejectHeld = false
                }
                if (joyPointerId != -1 && pid == joyPointerId) {
                    // 原版：拖动后松手保持方向；轻点（未拖动）则回中停止
                    if (!joyMoved) {
                        engine.me.dirX = 0f
                        engine.me.dirY = 0f
                        netDirX = 0f
                        netDirY = 0f
                    }
                    joyPointerId = -1
                }
            }
        }
        return true
    }

    private fun updateJoy() {
        if (hypot(joyKnobX - joyBaseX, joyKnobY - joyBaseY) > 18f) joyMoved = true
        var dx = joyKnobX - joyBaseX
        var dy = joyKnobY - joyBaseY
        val d = hypot(dx, dy)
        if (d > joyRadius) {
            dx = dx / d * joyRadius
            dy = dy / d * joyRadius
            joyKnobX = joyBaseX + dx
            joyKnobY = joyBaseY + dy
        }
        engine.me.dirX = dx / joyRadius
        engine.me.dirY = dy / joyRadius
        netDirX = engine.me.dirX
        netDirY = engine.me.dirY
    }

    private fun showNetDialog() {
        val input = EditText(context).apply {
            setText(lastNetUrl)
            hint = "ws://192.168.1.5:8787"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        AlertDialog.Builder(context)
            .setTitle("局域网联机")
            .setMessage("输入电脑上的服务器地址，手机与电脑需在同一 Wi-Fi。")
            .setView(input)
            .setPositiveButton("连接") { _, _ -> connectNet(input.text.toString().trim()) }
            .setNeutralButton("返回单机") { _, _ -> disconnectNet() }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun connectNet(url: String) {
        if (url.isEmpty()) return
        lastNetUrl = url
        net?.close()
        netStatus = "连接中…"
        val client = NetworkClient(
            url,
            onOpen = {
                val join = JSONObject()
                join.put("type", "join")
                join.put("name", "安卓玩家")
                net?.send(join.toString())
            },
            onMessage = { raw -> post { applyNetMessage(raw) } },
            onStatus = { s -> post { netStatus = s } }
        )
        net = client
        client.connect()
    }

    private fun disconnectNet() {
        net?.close()
        net = null
        netId = -1
        netAlive = true
        netStatus = "单机模式"
        netPendingSplit = false
        netPendingEject = false
        netEjectHeld = false
        netDirX = 0f
        netDirY = 0f
        engine.reset()
    }

    private fun parseColor(hex: String): Int = try {
        Color.parseColor(hex)
    } catch (_: Exception) {
        Color.rgb(120, 160, 220)
    }

    private fun applyNetMessage(raw: String) {
        val json = try { JSONObject(raw) } catch (_: Exception) { return }
        when (json.optString("type")) {
            "init" -> {
                netId = json.optInt("id")
                json.optJSONArray("pellets")?.let { arr ->
                    engine.pellets.clear()
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        engine.pellets.add(Pellet(
                            o.optDouble("x", 0.0).toFloat(),
                            o.optDouble("y", 0.0).toFloat(),
                            parseColor(o.optString("color")),
                            o.optInt("shape", 0)
                        ))
                    }
                }
                json.optJSONArray("viruses")?.let { arr ->
                    engine.viruses.clear()
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        engine.viruses.add(Virus(
                            o.optDouble("x", 0.0).toFloat(),
                            o.optDouble("y", 0.0).toFloat()
                        ))
                    }
                }
                netStatus = "已连接 · 玩家$netId"
            }
            "state" -> applyNetState(json)
        }
    }

    private fun applyNetState(json: JSONObject) {
        engine.setNetworkTime(json.optLong("t", engine.timeMs))
        val list = mutableListOf<Player>()
        json.optJSONArray("players")?.let { arr ->
            for (i in 0 until arr.length()) {
                val po = arr.getJSONObject(i)
                val color = parseColor(po.optString("color"))
                val p = Player(
                    po.optInt("id"),
                    po.optString("name"),
                    color,
                    po.optBoolean("bot")
                )
                p.score = po.optDouble("score", 0.0).toFloat()
                po.optJSONArray("cells")?.let { cellsArr ->
                    for (j in 0 until cellsArr.length()) {
                        val co = cellsArr.getJSONObject(j)
                        val c = Cell(
                            x = co.optDouble("x", 0.0).toFloat(),
                            y = co.optDouble("y", 0.0).toFloat(),
                            mass = co.optDouble("mass", 10.0).toFloat().coerceAtLeast(1f),
                            ownerId = p.id,
                            color = color,
                            name = p.name
                        )
                        c.fx = co.optDouble("fx", 1.0).toFloat()
                        c.fy = co.optDouble("fy", 0.0).toFloat()
                        c.netFade = co.optDouble("fade", 1.0).toFloat().coerceIn(0f, 1f)
                        p.cells.add(c)
                    }
                }
                list.add(p)
            }
        }
        engine.players.clear()
        engine.players.addAll(list)
        val myNetPlayer = engine.players.find { it.id == netId }
        if (myNetPlayer != null) engine.bindMe(myNetPlayer)
        netAlive = myNetPlayer?.cells?.isNotEmpty() == true

        engine.ejects.clear()
        json.optJSONArray("ejects")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                engine.ejects.add(EjectedMass(
                    o.optDouble("x", 0.0).toFloat(),
                    o.optDouble("y", 0.0).toFloat(),
                    0f, 0f,
                    parseColor(o.optString("color")),
                    o.optInt("ownerId"),
                    engine.timeMs
                ))
            }
        }
        json.optJSONArray("viruses")?.let { arr ->
            engine.viruses.clear()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                engine.viruses.add(Virus(
                    o.optDouble("x", 0.0).toFloat(),
                    o.optDouble("y", 0.0).toFloat()
                ))
            }
        }
        json.optJSONArray("pellets")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val idx = o.optInt("i", -1)
                if (idx in engine.pellets.indices) {
                    engine.pellets[idx] = Pellet(
                        o.optDouble("x", 0.0).toFloat(),
                        o.optDouble("y", 0.0).toFloat(),
                        parseColor(o.optString("color")),
                        o.optInt("shape", 0)
                    )
                }
            }
        }
    }

    private fun sendNetInput() {
        val c = net ?: return
        if (!c.connected) return
        val now = System.currentTimeMillis()
        if (now - netLastSend < 33) return
        netLastSend = now
        val msg = JSONObject()
        msg.put("type", "input")
        msg.put("dx", netDirX.toDouble())
        msg.put("dy", netDirY.toDouble())
        msg.put("split", netPendingSplit)
        msg.put("eject", netPendingEject)
        msg.put("ejectHeld", netEjectHeld)
        c.send(msg.toString())
        netPendingSplit = false
        netPendingEject = false
    }

    private fun wx(x: Float): Float = (x - camX) * zoom + viewW / 2f
    private fun wy(y: Float): Float = (y - camY) * zoom + viewH / 2f

    private fun render(canvas: Canvas) {
        // 摄像机跟随玩家质心 + 质量自适应缩放（视野更宽，贴近原版观测范围）
        val targetZoom = (155f / (massToRadius(totalMass(engine.me.cells).coerceAtLeast(10f)) + 95f))
            .coerceIn(0.36f, 1.35f)
        zoom += (targetZoom - zoom) * 0.08f
        val tx = centerX(engine.me.cells)
        val ty = centerY(engine.me.cells)
        camX += (tx - camX) * 0.12f
        camY += (ty - camY) * 0.12f

        canvas.drawColor(Color.rgb(13, 18, 32))

        // 网格背景
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f
        paint.color = Color.rgb(30, 40, 62)
        val grid = 100f * zoom
        if (grid > 8f) {
            var gx = wx(0f) % grid
            while (gx < viewW) { canvas.drawLine(gx, 0f, gx, viewH.toFloat(), paint); gx += grid }
            var gy = wy(0f) % grid
            while (gy < viewH) { canvas.drawLine(0f, gy, viewW.toFloat(), gy, paint); gy += grid }
        }

        // 世界边界
        paint.color = Color.rgb(80, 120, 200)
        paint.strokeWidth = 3f
        canvas.drawRect(wx(0f), wy(0f), wx(Cfg.WORLD), wy(Cfg.WORLD), paint)

        // 食物：原版是彩色小几何体（菱形/三角/圆）
        paint.style = Paint.Style.FILL
        val fr = maxOf(2.5f, 5.5f * zoom)
        val poly = Path()
        for (f in engine.pellets) {
            val sx = wx(f.x); val sy = wy(f.y)
            if (sx < -10 || sy < -10 || sx > viewW + 10 || sy > viewH + 10) continue
            paint.color = f.color
            when (f.shape) {
                0 -> { // 菱形
                    poly.reset()
                    poly.moveTo(sx, sy - fr); poly.lineTo(sx + fr, sy)
                    poly.lineTo(sx, sy + fr); poly.lineTo(sx - fr, sy); poly.close()
                    canvas.drawPath(poly, paint)
                }
                1 -> { // 三角
                    poly.reset()
                    poly.moveTo(sx, sy - fr); poly.lineTo(sx + fr * 0.9f, sy + fr * 0.8f)
                    poly.lineTo(sx - fr * 0.9f, sy + fr * 0.8f); poly.close()
                    canvas.drawPath(poly, paint)
                }
                else -> canvas.drawCircle(sx, sy, fr * 0.85f, paint) // 圆
            }
        }

        // 吐出物
        for (e in engine.ejects) {
            paint.color = e.color
            canvas.drawCircle(wx(e.x), wy(e.y), maxOf(3f, massToRadius(e.mass) * 0.5f * zoom), paint)
        }

        // 刺球：原版是带锯齿的绿色齿轮圆盘
        val virusPoly = Path()
        for (v in engine.viruses) {
            val sx = wx(v.x); val sy = wy(v.y)
            if (sx < -60 || sy < -60 || sx > viewW + 60 || sy > viewH + 60) continue
            val r = massToRadius(Cfg.VIRUS_MASS) * zoom
            virusPoly.reset()
            val teeth = 16
            for (k in 0 until teeth * 2) {
                val a = (Math.PI * 2 * k / (teeth * 2)).toFloat()
                val rr = if (k % 2 == 0) r * 1.16f else r * 0.94f
                val px = sx + cos(a) * rr; val py = sy + sin(a) * rr
                if (k == 0) virusPoly.moveTo(px, py) else virusPoly.lineTo(px, py)
            }
            virusPoly.close()
            paint.color = Color.rgb(31, 158, 79)
            canvas.drawPath(virusPoly, paint)
            paint.color = Color.rgb(45, 185, 104)
            canvas.drawCircle(sx, sy, r * 0.9f, paint)
            paint.color = Color.argb(46, 255, 255, 255)
            canvas.drawCircle(sx - r * 0.25f, sy - r * 0.25f, r * 0.3f, paint)
        }

        // 球球（按质量从小到大绘制，大球在上）
        val cells = mutableListOf<Cell>()
        for (p in engine.players) cells.addAll(p.cells)
        cells.sortBy { it.mass }
        for (c in cells) {
            val sx = wx(c.x); val sy = wy(c.y)
            val r = c.radius * zoom
            if (sx + r < 0 || sy + r < 0 || sx - r > viewW || sy - r > viewH) continue

            val isMe = c.ownerId == engine.me.id
            // 融合中的球逐渐淡出（质量已渐减→半径缩小，配合淡出更顺滑）
            val fade = if (c.netFade < 1f) (255 * c.netFade).toInt()
                       else if (c.mergingInto != null) (255 * (1f - c.mergeT * 0.75f).coerceIn(0.25f, 1f)).toInt()
                       else 255
            paint.alpha = fade
            // 外光晕
            paint.color = Color.argb(46, Color.red(c.color), Color.green(c.color), Color.blue(c.color))
            canvas.drawCircle(sx, sy, r * 1.14f, paint)
            // 径向渐变主体（高光在左上）
            val grad = RadialGradient(
                sx, sy, r,
                intArrayOf(lighten(c.color, 1.3f), c.color, darken(c.color, 0.62f)),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
            )
            paint.shader = grad
            canvas.drawCircle(sx, sy, r, paint)
            paint.shader = null
            // 描边
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = if (isMe) 3f else 2f
            paint.color = if (isMe) Color.argb(230, 255, 255, 255) else Color.argb(90, 0, 0, 0)
            canvas.drawCircle(sx, sy, r, paint)
            paint.style = Paint.Style.FILL
            // 高光点
            paint.color = Color.argb(77, 255, 255, 255)
            canvas.drawOval(sx - r * 0.56f, sy - r * 0.53f, sx - r * 0.08f, sy - r * 0.23f, paint)

            if (r > 20f) {
                textPaint.color = Color.WHITE
                textPaint.textAlign = Paint.Align.CENTER
                textPaint.setShadowLayer(4f, 0f, 0f, Color.argb(200, 0, 0, 0))
                textPaint.textSize = (r * 0.30f).coerceIn(13f, 36f)
                canvas.drawText(c.name, sx, sy - r * 0.05f, textPaint)
                textPaint.clearShadowLayer()
                if (r > 34f) {
                    textPaint.color = Color.argb(230, 255, 255, 255)
                    textPaint.textSize = (r * 0.2f).coerceIn(11f, 22f)
                    canvas.drawText(massLabel(c.mass), sx, sy + r * 0.38f, textPaint)
                }
            }
            paint.alpha = 255
        }

        // 玩家方向箭头（原版球体旁的 >>> 指示）
        if (!engine.gameOver && engine.me.cells.isNotEmpty()) {
            val main = engine.me.cells.maxByOrNull { it.mass }!!
            val mx = wx(main.x); val my = wy(main.y); val mr = main.radius * zoom
            val fx = main.fx; val fy = main.fy
            val px = -fy; val py = fx
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3f
            paint.color = Color.argb(217, 255, 120, 120)
            for (k in 0 until 3) {
                val ax = mx + fx * (mr + 14f + k * 14f)
                val ay = my + fy * (mr + 14f + k * 14f)
                canvas.drawLine(ax + px * 8f, ay + py * 8f, ax - fx * 9f, ay - fy * 9f, paint)
                canvas.drawLine(ax - fx * 9f, ay - fy * 9f, ax - px * 8f, ay - py * 8f, paint)
            }
            paint.style = Paint.Style.FILL
        }

        drawHud(canvas)
    }

    private fun drawHud(canvas: Canvas) {
        val pad = 24f
        val mass = totalMass(engine.me.cells)

        // 左上：分数
        paint.color = Color.argb(150, 0, 0, 0)
        paint.style = Paint.Style.FILL
        canvas.drawRoundRect(pad - 12f, pad - 10f, 320f, 108f, 18f, 18f, paint)
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.color = Color.WHITE
        textPaint.textSize = 32f
        canvas.drawText("体重 ${massLabel(mass)}", pad, pad + 34f, textPaint)
        textPaint.textSize = 24f
        textPaint.color = Color.rgb(180, 210, 255)
        canvas.drawText("积分 ${engine.me.score.toInt()}   排名 ${engine.rankOf(engine.me)}", pad, pad + 72f, textPaint)
        if (isNet) {
            textPaint.color = Color.rgb(120, 230, 160)
            textPaint.textSize = 20f
            textPaint.textAlign = Paint.Align.LEFT
            canvas.drawText(netStatus, pad, pad + 128f, textPaint)
        }

        // 右上：排行榜
        val boardX = viewW - 300f
        paint.color = Color.argb(150, 0, 0, 0)
        canvas.drawRoundRect(boardX - 12f, pad - 10f, viewW - pad + 12f, 214f, 18f, 18f, paint)
        textPaint.color = Color.rgb(255, 215, 120)
        textPaint.textSize = 24f
        canvas.drawText("排行榜", boardX, pad + 20f, textPaint)
        textPaint.textSize = 22f
        var y = pad + 54f
        for ((idx, p) in engine.leaderboard().withIndex()) {
            textPaint.color = if (p.id == engine.me.id) Color.rgb(120, 230, 160) else Color.WHITE
            canvas.drawText("${idx + 1}. ${p.name}", boardX, y, textPaint)
            textPaint.textAlign = Paint.Align.RIGHT
            canvas.drawText(massLabel(totalMass(p.cells)), viewW - pad, y, textPaint)
            textPaint.textAlign = Paint.Align.LEFT
            y += 32f
        }

        // 右上偏下：小地图（避开排行榜与右下按钮）
        val mmSize = 150f
        val mmX = viewW - mmSize - pad
        val mmY = pad + 226f
        paint.color = Color.argb(120, 0, 0, 0)
        canvas.drawRoundRect(mmX - 6f, mmY - 6f, mmX + mmSize + 6f, mmY + mmSize + 6f, 12f, 12f, paint)
        paint.style = Paint.Style.STROKE
        paint.color = Color.rgb(90, 130, 200)
        paint.strokeWidth = 2f
        canvas.drawRect(mmX, mmY, mmX + mmSize, mmY + mmSize, paint)
        paint.style = Paint.Style.FILL
        for (p in engine.players) {
            for (c in p.cells) {
                paint.color = c.color
                val r = maxOf(2.5f, massToRadius(c.mass) * mmSize / Cfg.WORLD * 3f)
                canvas.drawCircle(mmX + c.x / Cfg.WORLD * mmSize, mmY + c.y / Cfg.WORLD * mmSize, r, paint)
            }
        }

        // 操作按钮
        val br = 86f
        val by = viewH - br - 120f
        splitBtn = RectF(viewW - pad - br * 2f - 18f, by, viewW - pad - 18f, by + br)
        ejectBtn = RectF(viewW - pad - br, by + br + 16f, viewW - pad, by + br * 2f + 16f)
        netBtn = RectF(viewW - pad - br, by - br - 16f, viewW - pad, by - 16f)
        drawButton(canvas, splitBtn, "分裂", Color.rgb(233, 81, 81))
        drawButton(canvas, ejectBtn, "吐球", Color.rgb(46, 156, 246))
        drawButton(canvas, netBtn, "联机", Color.rgb(120, 140, 190))

        // 摇杆
        if (joyPointerId != -1) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 6f
            paint.color = Color.argb(120, 255, 255, 255)
            canvas.drawCircle(joyBaseX, joyBaseY, joyRadius, paint)
            paint.style = Paint.Style.FILL
            paint.color = Color.argb(160, 120, 180, 255)
            canvas.drawCircle(joyKnobX, joyKnobY, 52f, paint)
            paint.style = Paint.Style.FILL
        }

        // 新手提示
        if (engine.timeMs < 7000L) {
            paint.color = Color.argb(140, 0, 0, 0)
            canvas.drawRoundRect(viewW / 2f - 330f, viewH - 74f, viewW / 2f + 330f, viewH - 22f, 16f, 16f, paint)
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.color = Color.WHITE
            textPaint.textSize = 24f
            canvas.drawText("左侧滑动摇杆移动 · 分裂键追击 · 吐球键诱敌", viewW / 2f, viewH - 40f, textPaint)
        }

        if (engine.gameOver) drawGameOver(canvas)
        if (isNet && !netAlive) drawNetDead(canvas)
    }

    private fun drawNetDead(canvas: Canvas) {
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(180, 0, 0, 0)
        canvas.drawRect(0f, 0f, viewW.toFloat(), viewH.toFloat(), paint)
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.color = Color.rgb(255, 120, 120)
        textPaint.textSize = 58f
        canvas.drawText("你被吃掉了！", viewW / 2f, viewH / 2f - 40f, textPaint)
        textPaint.color = Color.WHITE
        textPaint.textSize = 28f
        canvas.drawText("即将复活，观战中…", viewW / 2f, viewH / 2f + 22f, textPaint)
    }

    private fun drawButton(canvas: Canvas, r: RectF, label: String, color: Int) {
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(90, 0, 0, 0)
        canvas.drawOval(r.left + 6f, r.top + 8f, r.right + 6f, r.bottom + 8f, paint)
        paint.color = color
        canvas.drawOval(r, paint)
        paint.color = Color.argb(120, 255, 255, 255)
        canvas.drawOval(r.left + 10f, r.top + 10f, r.right - 10f, r.centerY(), paint)
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.color = Color.WHITE
        textPaint.textSize = 32f
        canvas.drawText(label, r.centerX(), r.centerY() + 11f, textPaint)
    }

    private fun drawGameOver(canvas: Canvas) {
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(190, 0, 0, 0)
        canvas.drawRect(0f, 0f, viewW.toFloat(), viewH.toFloat(), paint)
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.color = Color.rgb(255, 120, 120)
        textPaint.textSize = 72f
        canvas.drawText("你被吃掉了！", viewW / 2f, viewH / 2f - 80f, textPaint)
        textPaint.color = Color.WHITE
        textPaint.textSize = 34f
        canvas.drawText("积分 ${engine.me.score.toInt()}   点击屏幕重新开始", viewW / 2f, viewH / 2f + 20f, textPaint)
    }

    private fun darken(color: Int, f: Float): Int = Color.rgb(
        (Color.red(color) * f).toInt().coerceAtMost(255),
        (Color.green(color) * f).toInt().coerceAtMost(255),
        (Color.blue(color) * f).toInt().coerceAtMost(255)
    )

    private fun lighten(color: Int, f: Float): Int = Color.rgb(
        (Color.red(color) + (255 - Color.red(color)) * (f - 1f).coerceAtLeast(0f)).toInt().coerceAtMost(255),
        (Color.green(color) + (255 - Color.green(color)) * (f - 1f).coerceAtLeast(0f)).toInt().coerceAtMost(255),
        (Color.blue(color) + (255 - Color.blue(color)) * (f - 1f).coerceAtLeast(0f)).toInt().coerceAtMost(255)
    )

    /** 原版体重单位：1克≈2质量分，千进制显示 */
    private fun massLabel(m: Float): String {
        val g = m / 2f
        return when {
            g >= 1_000_000f -> String.format("%.1f百万吨", g / 1_000_000f)
            g >= 1000f -> if (g >= 10000f) String.format("%.0f千克", g / 1000f) else String.format("%.1f千克", g / 1000f)
            else -> "${g.toInt()}克"
        }
    }

    private inner class GameLoop(private val holder: SurfaceHolder) : Thread() {
        @Volatile var running = true

        override fun run() {
            var last = System.nanoTime()
            while (running && !isInterrupted) {
                val now = System.nanoTime()
                val dt = ((now - last) / 1_000_000f).coerceIn(0f, 50f) / 1000f
                last = now
                if (isNet) sendNetInput() else engine.update(dt)
                var canvas: Canvas? = null
                try {
                    canvas = holder.lockCanvas()
                    if (canvas != null) render(canvas)
                } catch (_: Exception) {
                } finally {
                    if (canvas != null) holder.unlockCanvasAndPost(canvas)
                }
                try { sleep(12) } catch (_: InterruptedException) { break }
            }
        }
    }
}
