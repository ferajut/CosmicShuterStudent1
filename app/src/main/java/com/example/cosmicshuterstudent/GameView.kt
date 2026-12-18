package com.example.cosmicshooterstudent

import android.app.AlertDialog
import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.widget.CheckBox
import kotlin.math.roundToInt
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import com.example.cosmicshuterstudent.Bullet
import com.example.cosmicshuterstudent.Enemy
import com.example.cosmicshuterstudent.Player
import kotlin.math.hypot
import kotlin.random.Random

class GameView(context: Context, attrs: AttributeSet?) :
    SurfaceView(context, attrs), Runnable {

    private companion object {
        const val BULLET_RADIUS = 10f
    }

    private enum class Mode(val title: String, val lives: Int) {
        CLASSIC("До первого пропуска", 1),
        SURVIVAL("Три жизни", 3),
        ENDLESS("Бесконечная игра", 0)
    }

    private data class Settings(val mode: Mode, val hard: Boolean)

    private var settings = Settings(Mode.SURVIVAL, false)
    private var menu: AlertDialog? = null
    @Volatile private var inMenu = true
    @Volatile private var gameOver = false
    private var nextGame: Settings? = null
    private var missed = 0
    private var lives = 0
    private var tone: ToneGenerator? = null
    private val density = resources.displayMetrics.density
    private val overlayPaint = Paint().apply { color = 0xCC000000.toInt() }
    private val menuPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.RIGHT
    }

    private val player = Player(x = 0f, y = 0f, width = 80f, height = 100f)
    private val enemies = mutableListOf<Enemy>()
    private val bullets = mutableListOf<Bullet>()
    private var score = 0
    private var enemySpawnCounter = 0
    private var boardWidth = 0
    private var boardHeight = 0

    private val playerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLUE }
    private val enemyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.RED }
    private val bulletPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.YELLOW }
    private val cockpitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.CYAN }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 50f
        typeface = Typeface.DEFAULT_BOLD
    }
    private val gameOverPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.RED
        textSize = 80f
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }

    private val inputLock = Any()
    private var pointerId = -1
    private var touchX = 0f
    private var touchY = 0f
    private var pendingShots = 0

    private val vibrator = context.getSystemService(Vibrator::class.java)
    private var thread: Thread? = null
    @Volatile private var isRunning = false

    init {
        holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) = Unit

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                stopGame()
                if (width <= 0 || height <= 0) return
                textPaint.textSize = minOf(16f * density, width / 23f)
                menuPaint.textSize = textPaint.textSize
                gameOverPaint.textSize = minOf(32f * density, width / 7f)
                boardWidth = width
                boardHeight = height
                startGame()
                if (inMenu && menu == null) showModes()
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                stopGame()
            }
        })
    }

    override fun onDetachedFromWindow() {
        menu?.dismiss()
        super.onDetachedFromWindow()
    }

    private fun showModes() {
        if (!isAttachedToWindow || menu != null) return
        val hardMode = CheckBox(context).apply {
            text = "Повышенная сложность"
            isChecked = settings.hard
            setPadding(12, 16, 12, 16)
        }
        val choices = Mode.values().map { it.title }.toTypedArray()
        val window = AlertDialog.Builder(context)
            .setTitle("Космическая стрелялка")
            .setSingleChoiceItems(choices, settings.mode.ordinal, null)
            .setView(hardMode)
            .setCancelable(false)
            .setPositiveButton("Играть") { dialog, _ ->
                val position = (dialog as AlertDialog).listView.checkedItemPosition
                synchronized(inputLock) {
                    nextGame = Settings(Mode.values()[position], hardMode.isChecked)
                }
            }
            .create()
        menu = window
        window.setOnDismissListener { menu = null }
        window.show()
    }

    private fun resetGame(options: Settings) {
        settings = options
        enemies.clear()
        bullets.clear()
        player.x = boardWidth / 2f
        player.y = (boardHeight - 200f).coerceAtLeast(boardHeight / 2f)
        score = 0
        missed = 0
        lives = options.mode.lives
        enemySpawnCounter = 0
        pointerId = -1
        pendingShots = 0
        gameOver = false
        inMenu = false
    }

    private fun startGame() {
        tone = try {
            ToneGenerator(AudioManager.STREAM_MUSIC, 45)
        } catch (_: RuntimeException) {
            null
        }
        isRunning = true
        thread = Thread(this, "CosmicShuter").also { it.start() }
    }

    private fun stopGame() {
        isRunning = false
        thread?.join()
        thread = null
        tone?.release()
        tone = null
        synchronized(inputLock) {
            pointerId = -1
            pendingShots = 0
        }
    }

    override fun run() {
        while (isRunning) {
            update()
            draw()
            Thread.sleep(16)
        }
    }

    private fun update() {
        synchronized(inputLock) {
            nextGame?.let {
                resetGame(it)
                nextGame = null
            }
            if (inMenu || gameOver) return

            if (pointerId != -1) {
                val dx = touchX - player.x
                val dy = touchY - player.y
                val distance = hypot(dx, dy)
                if (distance > 5f) {
                    val step = minOf(20f, distance) / distance
                    player.x += dx * step
                    player.y += dy * step
                }
            }

            val edgeX = minOf(player.width / 2f, boardWidth / 2f)
            val edgeY = minOf(player.height / 2f, boardHeight / 2f)
            player.x = player.x.coerceIn(edgeX, boardWidth - edgeX)
            player.y = player.y.coerceIn(edgeY, boardHeight - edgeY)
            repeat(pendingShots) { shoot() }
            pendingShots = 0
        }

        for (bullet in bullets) bullet.y -= bullet.speed
        bullets.removeAll { it.y + BULLET_RADIUS < 0f }
        for (enemy in enemies) enemy.y += enemy.speed

        val shots = bullets.iterator()
        while (shots.hasNext()) {
            val bullet = shots.next()
            val hit = enemies.indexOfFirst { enemy ->
                val dx = bullet.x - enemy.x
                val dy = bullet.y - enemy.y
                val radius = BULLET_RADIUS + enemy.size / 2f
                dx * dx + dy * dy < radius * radius
            }
            if (hit >= 0) {
                shots.remove()
                enemies.removeAt(hit)
                score++
                tone?.startTone(ToneGenerator.TONE_PROP_ACK, 90)
                vibrate()
            }
        }

        val before = enemies.size
        enemies.removeAll { it.y + it.size / 2f >= boardHeight }
        val escaped = before - enemies.size
        missed += escaped
        if (settings.mode != Mode.ENDLESS) {
            lives = (lives - escaped).coerceAtLeast(0)
            if (lives == 0) {
                gameOver = true
                return
            }
        }

        enemySpawnCounter++
        val spawnDelay = if (settings.hard) 20 else 30
        if (enemySpawnCounter >= spawnDelay) {
            spawnEnemy()
            enemySpawnCounter = 0
        }
    }

    private fun draw() {
        val canvas = holder.lockCanvas() ?: return
        try {
            canvas.drawColor(Color.BLACK)
            if (inMenu) return

            val halfWidth = player.width / 2f
            val halfHeight = player.height / 2f
            canvas.drawRoundRect(
                player.x - halfWidth, player.y - halfHeight,
                player.x + halfWidth, player.y + halfHeight,
                20f, 20f, playerPaint
            )
            canvas.drawCircle(player.x, player.y - halfHeight * 0.3f, 15f, cockpitPaint)

            for (enemy in enemies) {
                canvas.drawCircle(enemy.x, enemy.y, enemy.size / 2f, enemyPaint)
            }
            for (bullet in bullets) {
                canvas.drawCircle(bullet.x, bullet.y, BULLET_RADIUS, bulletPaint)
            }
            val left = 12f * density
            val row = 23f * density
            canvas.drawText("Счёт: $score", left, row, textPaint)
            val resolved = score + missed
            val percent = if (resolved == 0) 0 else (100f * score / resolved).roundToInt()
            val stats = "Пропущено: $missed   Сбито: $percent%"
            canvas.drawText(stats, left, row * 2f, textPaint)
            if (settings.mode != Mode.ENDLESS) {
                canvas.drawText("Жизни: $lives", left, row * 3f, textPaint)
            }
            if (gameOver) {
                val centerX = boardWidth / 2f
                val centerY = boardHeight / 2f
                canvas.drawRoundRect(0f, centerY - row * 2f, boardWidth.toFloat(),
                    centerY + row * 2f, 0f, 0f, overlayPaint)
                canvas.drawText("GAME OVER", centerX, centerY, gameOverPaint)
                val hint = "Коснись, чтобы начать заново"
                val x = centerX - textPaint.measureText(hint) / 2f
                canvas.drawText(hint, x, centerY + row * 1.4f, textPaint)
            }
            canvas.drawText("Режим", boardWidth - left, row, menuPaint)
        } finally {
            holder.unlockCanvasAndPost(canvas)
        }
    }

    private fun spawnEnemy() {
        val size = Random.nextFloat() * 54f + 42f
        val margin = minOf(size / 2f, boardWidth / 2f)
        val x = margin + Random.nextFloat() * (boardWidth - 2f * margin)
        val speed = (3f + (96f - size) / 10f) * if (settings.hard) 1.4f else 1f
        enemies.add(Enemy(x, -size / 2f, size, speed))
    }

    @Suppress("DEPRECATION")
    private fun vibrate() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator?.vibrate(VibrationEffect.createOneShot(50, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            vibrator?.vibrate(50)
        }
    }

    private fun shoot() {
        tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 55)
        bullets.add(Bullet(player.x, player.y - player.height / 2f))
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        synchronized(inputLock) {
            if (inMenu) return true
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                if (event.x >= boardWidth - 82f * density && event.y <= 42f * density) {
                    inMenu = true
                    pointerId = -1
                    pendingShots = 0
                    post { showModes() }
                    return true
                }
                if (gameOver) {
                    nextGame = settings
                    return true
                }
            }
            if (gameOver) return true
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pointerId = event.getPointerId(0)
                    touchX = event.x
                    touchY = event.y
                }
                MotionEvent.ACTION_POINTER_DOWN -> pendingShots = (pendingShots + 1).coerceAtMost(32)
                MotionEvent.ACTION_MOVE -> {
                    val index = event.findPointerIndex(pointerId)
                    if (index >= 0) {
                        touchX = event.getX(index)
                        touchY = event.getY(index)
                    }
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    if (event.getPointerId(event.actionIndex) == pointerId) {
                        val index = if (event.actionIndex == 0) 1 else 0
                        pointerId = event.getPointerId(index)
                        touchX = event.getX(index)
                        touchY = event.getY(index)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> pointerId = -1
            }
        }
        return true
    }
}

