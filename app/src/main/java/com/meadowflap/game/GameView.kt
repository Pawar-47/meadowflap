package com.meadowflap.game

import android.content.Context
import android.graphics.*
import android.os.Looper
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import kotlin.math.*
import kotlin.random.Random

class GameView(context: Context) : SurfaceView(context), SurfaceHolder.Callback, Runnable {

    private enum class GameState { TITLE_MENU, PLAYING, PAUSED, GAME_OVER }
    private enum class GameMode(
        val id: String,
        val label: String,
        val gravity: Float,
        val flapVel: Float,
        val baseSpeed: Float,
        val maxSpeed: Float,
        val spawnSpacing: Float,
        val movingAfter: Int,
        val dewdropChance: Float
    ) {
        CLASSIC("classic", "Classic", 1580f, -515f, 248f, 370f, 485f, 999, 0.42f),
        BREEZY("breezy", "Breezy", 1280f, -465f, 215f, 290f, 535f, 999, 0.50f),
        DASH("dash", "Meadow Dash", 1720f, -545f, 295f, 435f, 450f, 4, 0.65f)
    }

    private enum class TimePhase(val label: String) {
        DAY("Day"),
        NOON("Noon"),
        NIGHT("Night")
    }

    private enum class WeatherType(val label: String) {
        SUNNY("Sunny"),
        RAIN("Rain"),
        SNOW("Snowfall")
    }

    private enum class MedalTier(val label: String, val color: Int) {
        NONE("Reach 10+ for Bronze", Color.rgb(167, 243, 208)),
        BRONZE("Bronze Medal", Color.rgb(253, 186, 116)),
        SILVER("Silver Medal", Color.rgb(186, 230, 253)),
        GOLD("Gold Medal", Color.rgb(253, 224, 71)),
        EMERALD("Emerald Master", Color.rgb(110, 231, 183))
    }

    private data class PipeObstacle(
        var x: Float,
        val baseGapTop: Float,
        val gapHeight: Float,
        val pillarIndex: Int,
        val bobAmplitude: Float = 0f,
        val bobSpeed: Float = 0f,
        var bobPhase: Float = 0f,
        var passed: Boolean = false,
        var dripPhase: Float = 0f,
        var dewdropActive: Boolean = false,
        var dewdropOffsetY: Float = 0f,
        var dewdropPulse: Float = 0f
    )

    private data class WeatherDrop(
        var x: Float,
        var y: Float,
        val speed: Float,
        val size: Float,
        var phase: Float
    )

    private data class DistantBird(
        var x: Float,
        var y: Float,
        val speed: Float,
        var wingPhase: Float,
        val scale: Float
    )

    private data class Firefly(
        var x: Float,
        var y: Float,
        val vx: Float,
        var phase: Float
    )

    private data class WindWisp(
        var x: Float,
        val y: Float,
        val len: Float,
        val vx: Float,
        var alpha: Float
    )

    private data class Particle(
        var x: Float,
        var y: Float,
        var vx: Float,
        var vy: Float,
        var rot: Float,
        val vRot: Float,
        val radius: Float,
        var alpha: Float,
        val color: Int,
        val isFeather: Boolean
    )

    private data class FloatingPopup(
        var x: Float,
        var y: Float,
        val vy: Float,
        var alpha: Float,
        val text: String,
        val color: Int
    )

    companion object {
        private const val WORLD_H = 768f
        private const val GROUND_Y = 674f
        private const val GROUND_H = WORLD_H - GROUND_Y
        private const val BG_W = 1376f
        private const val PILLAR_W = 120f
        private const val PILLAR_GAP = 196f
        private const val BIRD_HIT_R = 19f

        private const val TIME_PHASE_DURATION = 26f
        private const val BG_SWITCH_DURATION = 20f
        private const val BG_FADE_DURATION = 4.6f
        private const val PILLAR_SWITCH_DURATION = 16f
        private const val PREFS_NAME = "meadow_flap_prefs"
        private const val KEY_BEST_PREFIX = "best_score_"
        private const val KEY_MUTED = "is_muted"
    }

    private val sound = SoundEffects()
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Volatile
    private var running = false
    private var renderThread: Thread? = null
    private val loopLock = Any()
    private var renderLooper: Looper? = null
    private var surfaceReady = false
    private var activityResumed = false
    private var deathSceneTime = 0f

    private var viewW = 1080
    private var viewH = 1920
    private var worldW = 432f
    private var scaleToScreen = 1f

    @Volatile
    private var gameState = GameState.TITLE_MENU
    private var currentMode = GameMode.CLASSIC
    private val bestScores = mutableMapOf(
        GameMode.CLASSIC to prefs.getInt(KEY_BEST_PREFIX + GameMode.CLASSIC.id, 0),
        GameMode.BREEZY to prefs.getInt(KEY_BEST_PREFIX + GameMode.BREEZY.id, 0),
        GameMode.DASH to prefs.getInt(KEY_BEST_PREFIX + GameMode.DASH.id, 0)
    )

    private var score = 0
    private var scorePopTimer = 0f
    private var isNewBestRun = false
    private var cleanSwoops = 0
    private var dewdropsCollected = 0
    private var pipesCleared = 0
    private var gameOverCooldown = 0f

    private var birdY = 300f
    private var birdVy = 0f
    private var birdRot = 0f
    private var birdSquash = 0f
    private var flapAnim = 0f
    private var blinkTimer = 2.4f
    private var blinkProgress = 0f

    private var skyScroll = 0f
    private var groundScroll = 0f
    private var idleTime = 0f
    private var envTime = 0f
    private var flashAlpha = 0f
    private var shakeTime = 0f

    // Automatic Day -> Noon -> Night weights
    private var currentTimePhase = TimePhase.DAY
    private var dayW = 1f
    private var noonW = 0f
    private var nightW = 0f

    // Automatic Random Weather cycle
    private var currentWeather = WeatherType.SUNNY
    private var weatherTimer = 0f
    private var nextWeatherDuration = 28f
    private var sunnyW = 1f
    private var rainW = 0f
    private var snowW = 0f

    // Non-repeating Background & Pillar decks
    private val backgrounds: List<Bitmap>
    private val pillars: List<Bitmap>
    private val birdPath = Path()
    private val birdBodyShader = RadialGradient(-8f, -17f, 60f, intArrayOf(0xffffe4a0.toInt(), 0xffc8863a.toInt(), 0xff724725.toInt()), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
    private val birdWingShader = LinearGradient(-24f, -12f, 4f, 20f, 0xffe2b672.toInt(), 0xff77482c.toInt(), Shader.TileMode.CLAMP)
    private val birdHeadShader = RadialGradient(15f, -19f, 32f, intArrayOf(0xffffe2a0.toInt(), 0xffd4954d.toInt(), 0xff9b5b2c.toInt()), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
    private val catFaceShader = RadialGradient(-21f, -48f, 37f, intArrayOf(0xffe6bd8d.toInt(), 0xffb47b55.toInt(), 0xff634735.toInt()), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
    private val catFurShader = LinearGradient(0f, -65f, 0f, 3f, 0xffd0a179.toInt(), 0xff674634.toInt(), Shader.TileMode.CLAMP)
    private val sunHalo = RadialGradient(0f, 0f, 138f, intArrayOf(0x66ffdc8a, 0x2effc266, 0x00ffb347), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
    private val sunCorona = RadialGradient(0f, 0f, 74f, intArrayOf(0x4dffd98a, 0x2bffb85c, 0x00ff9d3d), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
    private val sunCore = RadialGradient(-8f, -9f, 36f, intArrayOf(0xffffffff.toInt(), 0xfffff3c4.toInt(), 0xfffdb43a.toInt(), 0xffef7a12.toInt()), floatArrayOf(0f, 0.42f, 0.78f, 1f), Shader.TileMode.CLAMP)
    private val sunSpots = listOf(Triple(-8f, 6f, 3.4f), Triple(4.5f, -6.5f, 2.2f), Triple(9f, 8.5f, 1.6f))
    private val weatherHaze = LinearGradient(0f, 0f, 0f, GROUND_Y, 0x402c4254, 0x10c4d6db, Shader.TileMode.CLAMP)
    private val snowHaze = LinearGradient(0f, 0f, 0f, GROUND_Y, 0x25d6e7f1, 0x50e5eef2, Shader.TileMode.CLAMP)
    private val pillarRimLight = LinearGradient(0f, 0f, PILLAR_W, 0f, 0x35fff2c9, 0x001b160d, Shader.TileMode.CLAMP)
    private var lastTint = -1

    private var bgDeck = mutableListOf<Int>()
    private var currentBgIdx = 0
    private var nextBgIdx = 1
    private var bgFade = 0f
    private var bgTimer = 0f

    private var pillarDeck = mutableListOf<Int>()
    private var currentPillarIdx = 0
    private var pillarTimer = 0f

    private val pipes = mutableListOf<PipeObstacle>()
    private var lastGapTop = 240f
    private val particles = mutableListOf<Particle>()
    private val wisps = mutableListOf<WindWisp>()
    private val popups = mutableListOf<FloatingPopup>()

    private val distantBirds = mutableListOf<DistantBird>()
    private val fireflies = mutableListOf<Firefly>()
    private val rainDrops = mutableListOf<WeatherDrop>()
    private val snowFlakes = mutableListOf<WeatherDrop>()
    private val stars = List(45) { i ->
        Triple(((i * 97 + 19) % 1000) / 1000f, ((i * 53 + 11) % 520) / 1000f, i * 0.6f)
    }

    // Reusable drawing objects to minimize GC allocations inside the 60fps loop
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tintLayerPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val colorMatrix = ColorMatrix()
    private val tmpSrc = Rect()
    private val tmpDst = RectF()

    // Interactive HUD & Overlay Touch Hitboxes (in logical world coords)
    private val pauseBtnRect = RectF()
    private val muteBtnRect = RectF()
    private val modeBtnRects = Array(3) { RectF() }
    private val primaryCtaRect = RectF()
    private val secondaryBtnRect = RectF()
    private val tertiaryBtnRect = RectF()

    init {
        holder.addCallback(this)
        isFocusable = true
        sound.isMuted = prefs.getBoolean(KEY_MUTED, false)

        val res = context.resources
        backgrounds = listOf(
            BitmapFactory.decodeResource(res, R.drawable.bg_meadow_25d),
            BitmapFactory.decodeResource(res, R.drawable.bg_autumn_25d),
            BitmapFactory.decodeResource(res, R.drawable.bg_highland_25d),
            BitmapFactory.decodeResource(res, R.drawable.bg_sage_25d),
            BitmapFactory.decodeResource(res, R.drawable.bg_frost_25d),
            BitmapFactory.decodeResource(res, R.drawable.bg_amber_mist_25d)
        )
        pillars = listOf(
            BitmapFactory.decodeResource(res, R.drawable.pillar_oak_25d),
            BitmapFactory.decodeResource(res, R.drawable.pillar_stone_25d),
            BitmapFactory.decodeResource(res, R.drawable.pillar_birch_25d),
            BitmapFactory.decodeResource(res, R.drawable.pillar_basalt_25d)
        )

        distantBirds.add(DistantBird(240f, 210f, 46f, 0.4f, 0.9f))
        distantBirds.add(DistantBird(278f, 196f, 44f, 1.3f, 0.75f))
        distantBirds.add(DistantBird(780f, 248f, 38f, 2.1f, 0.8f))

        repeat(24) {
            fireflies.add(
                Firefly(
                    x = Random.nextFloat() * 1380f,
                    y = GROUND_Y - 30f - Random.nextFloat() * 230f,
                    vx = -18f - Random.nextFloat() * 25f,
                    phase = Random.nextFloat() * 6.28f
                )
            )
        }

        repeat(110) {
            rainDrops.add(
                WeatherDrop(
                    x = Random.nextFloat() * worldW,
                    y = Random.nextFloat() * GROUND_Y,
                    speed = 650f + Random.nextFloat() * 260f,
                    size = 13f + Random.nextFloat() * 10f,
                    phase = 0f
                )
            )
        }
        repeat(90) {
            snowFlakes.add(
                WeatherDrop(
                    x = Random.nextFloat() * worldW,
                    y = Random.nextFloat() * GROUND_Y,
                    speed = 52f + Random.nextFloat() * 68f,
                    size = 2.2f + Random.nextFloat() * 3.2f,
                    phase = Random.nextFloat() * 6.28f
                )
            )
        }

        resetDecks()
        updateTouchTargets()
    }

    private fun smoothstep(t: Float): Float {
        val c = t.coerceIn(0f, 1f)
        return c * c * (3f - 2f * c)
    }

    private fun medalForScore(value: Int): MedalTier = when {
        value >= 80 -> MedalTier.EMERALD
        value >= 50 -> MedalTier.GOLD
        value >= 25 -> MedalTier.SILVER
        value >= 10 -> MedalTier.BRONZE
        else -> MedalTier.NONE
    }

    private fun resetDecks() {
        bgDeck = (0 until backgrounds.size).shuffled().toMutableList()
        currentBgIdx = bgDeck.removeAt(0)
        nextBgIdx = bgDeck.removeAt(0)
        bgFade = 0f
        bgTimer = 0f

        pillarDeck = (0 until pillars.size).shuffled().toMutableList()
        currentPillarIdx = pillarDeck.removeAt(0)
        pillarTimer = 0f

        currentWeather = WeatherType.entries[Random.nextInt(WeatherType.entries.size)]
        sunnyW = if (currentWeather == WeatherType.SUNNY) 1f else 0f
        rainW = if (currentWeather == WeatherType.RAIN) 1f else 0f
        snowW = if (currentWeather == WeatherType.SNOW) 1f else 0f
        weatherTimer = 0f
        nextWeatherDuration = 24f + Random.nextFloat() * 12f
    }

    private fun advanceBackgroundDeck() {
        currentBgIdx = nextBgIdx
        if (bgDeck.isEmpty()) {
            bgDeck = (0 until backgrounds.size).filter { it != currentBgIdx }.shuffled().toMutableList()
        }
        nextBgIdx = bgDeck.removeAt(0)
        bgFade = 0f
    }

    private fun advancePillarDeck() {
        if (pillarDeck.isEmpty()) {
            pillarDeck = (0 until pillars.size).filter { it != currentPillarIdx }.shuffled().toMutableList()
        }
        currentPillarIdx = pillarDeck.removeAt(0)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceReady = true
        startLoopIfReady()
    }

    @Synchronized
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        viewW = max(1, width)
        viewH = max(1, height)
        scaleToScreen = viewH / WORLD_H
        worldW = viewW / scaleToScreen
        updateTouchTargets()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = false
        stopLoop()
    }

    private fun updateTouchTargets() {
        val topY = 24f
        muteBtnRect.set(worldW - 56f, topY, worldW - 14f, topY + 42f)
        pauseBtnRect.set(worldW - 108f, topY, worldW - 66f, topY + 42f)
    }

    fun resumeGameLoop() {
        activityResumed = true
        startLoopIfReady()
    }

    private fun startLoopIfReady() {
        if (running || !surfaceReady || !activityResumed) return
        running = true
        renderThread = Thread(this, "MeadowFlapLoop").apply { start() }
    }

    fun pauseGameLoop() {
        activityResumed = false
        if (gameState == GameState.PLAYING) gameState = GameState.PAUSED
        stopLoop()
    }

    private fun stopLoop() {
        synchronized(loopLock) {
            running = false
            renderLooper?.quit()
        }
        try {
            renderThread?.join()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        renderThread = null
    }

    fun releaseResources() {
        pauseGameLoop()
        sound.release()
    }

    @Synchronized
    fun handleBackPress(): Boolean {
        return when (gameState) {
            GameState.PLAYING -> {
                gameState = GameState.PAUSED
                true
            }
            GameState.PAUSED, GameState.GAME_OVER -> {
                resetRun()
                gameState = GameState.TITLE_MENU
                true
            }
            GameState.TITLE_MENU -> false
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            val wx = event.x / scaleToScreen
            val wy = event.y / scaleToScreen
            handleTap(wx, wy)
            return true
        }
        return super.onTouchEvent(event)
    }

    @Synchronized
    private fun handleTap(wx: Float, wy: Float) {
        // 1. Always check Mute button in top-right HUD
        if (muteBtnRect.contains(wx, wy)) {
            sound.isMuted = !sound.isMuted
            prefs.edit().putBoolean(KEY_MUTED, sound.isMuted).apply()
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            return
        }

        // 2. Check Pause/Resume button when playing or paused
        if ((gameState == GameState.PLAYING || gameState == GameState.PAUSED) && pauseBtnRect.contains(wx, wy)) {
            gameState = if (gameState == GameState.PLAYING) GameState.PAUSED else GameState.PLAYING
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            return
        }

        when (gameState) {
            GameState.TITLE_MENU -> {
                for (i in GameMode.entries.indices) {
                    if (modeBtnRects[i].contains(wx, wy)) {
                        currentMode = GameMode.entries[i]
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        return
                    }
                }
                if (primaryCtaRect.contains(wx, wy)) startNewRunAndFlap()
            }
            GameState.PLAYING -> {
                performFlap()
            }
            GameState.PAUSED -> {
                when {
                    primaryCtaRect.contains(wx, wy) -> {
                        gameState = GameState.PLAYING
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    }
                    secondaryBtnRect.contains(wx, wy) -> {
                        startNewRunAndFlap()
                    }
                    tertiaryBtnRect.contains(wx, wy) -> {
                        resetRun()
                        gameState = GameState.TITLE_MENU
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    }
                }
            }
            GameState.GAME_OVER -> {
                if (gameOverCooldown > 0f) return
                when {
                    secondaryBtnRect.contains(wx, wy) -> {
                        resetRun()
                        gameState = GameState.TITLE_MENU
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    }
                    primaryCtaRect.contains(wx, wy) || wy < 360f -> {
                        startNewRunAndFlap()
                    }
                }
            }
        }
    }

    private fun startNewRunAndFlap() {
        resetRun()
        gameState = GameState.PLAYING
        performFlap()
    }

    private fun performFlap() {
        birdVy = currentMode.flapVel
        birdRot = -0.44f
        birdSquash = 1f
        flapAnim = 1f
        sound.playFlap()
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        spawnFlapParticles()
    }

    private fun resetRun() {
        gameOverCooldown = 0f
        deathSceneTime = 0f
        birdY = 300f
        birdVy = 0f
        birdRot = 0f
        birdSquash = 0f
        flapAnim = 0f
        pipes.clear()
        particles.clear()
        wisps.clear()
        popups.clear()
        score = 0
        scorePopTimer = 0f
        isNewBestRun = false
        pipesCleared = 0
        cleanSwoops = 0
        dewdropsCollected = 0
        lastGapTop = 240f
        envTime = 0f
        flashAlpha = 0f
        shakeTime = 0f
        resetDecks()
    }

    private fun spawnFlapParticles() {
        val birdX = min(worldW * 0.26f, 240f)
        repeat(6) { i ->
            val isFeather = i < 2
            particles.add(
                Particle(
                    x = birdX - 18f + (Random.nextFloat() - 0.5f) * 10f,
                    y = birdY + 6f + (Random.nextFloat() - 0.5f) * 12f,
                    vx = -85f - Random.nextFloat() * 95f,
                    vy = 35f + (Random.nextFloat() - 0.5f) * 90f,
                    rot = Random.nextFloat() * 6.28f,
                    vRot = (Random.nextFloat() - 0.5f) * 8f,
                    radius = if (isFeather) 5f + Random.nextFloat() * 2.5f else 2.8f + Random.nextFloat() * 2.8f,
                    alpha = 0.95f,
                    color = if (isFeather) Color.rgb(254, 243, 199) else if (i % 2 == 0) Color.WHITE else Color.rgb(253, 224, 71),
                    isFeather = isFeather
                )
            )
        }
        wisps.add(
            WindWisp(
                x = birdX - 24f,
                y = birdY + (Random.nextFloat() - 0.5f) * 14f,
                len = 20f + Random.nextFloat() * 14f,
                vx = -230f,
                alpha = 0.65f
            )
        )
    }

    private fun spawnPipe(spawnX: Float) {
        val delta = (Random.nextFloat() - 0.5f) * 210f
        val gapTop = (lastGapTop + delta).coerceIn(105f, 385f)
        lastGapTop = gapTop
        val hasDew = Random.nextFloat() < currentMode.dewdropChance
        val shouldBob = pipesCleared >= currentMode.movingAfter
        pipes.add(
            PipeObstacle(
                x = spawnX,
                baseGapTop = gapTop,
                gapHeight = PILLAR_GAP,
                pillarIndex = currentPillarIdx,
                bobAmplitude = if (shouldBob) 18f + Random.nextFloat() * 14f else 0f,
                bobSpeed = if (shouldBob) 1.5f + Random.nextFloat() * 0.9f else 0f,
                bobPhase = Random.nextFloat() * 6.28f,
                dewdropActive = hasDew,
                dewdropOffsetY = (Random.nextFloat() - 0.5f) * 44f
            )
        )
    }

    override fun run() {
        Looper.prepare()
        val looper = Looper.myLooper() ?: return
        synchronized(loopLock) {
            if (!running) return
            renderLooper = looper
        }
        val choreographer = Choreographer.getInstance()
        var lastFrameNs = 0L
        val callback = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (!running) return
                val dt = if (lastFrameNs == 0L) 0f else
                    ((frameTimeNanos - lastFrameNs) / 1_000_000_000f).coerceIn(0f, 0.05f)
                lastFrameNs = frameTimeNanos
                val canvas = try { holder.lockHardwareCanvas() } catch (_: IllegalStateException) { null }
                if (canvas != null) {
                    try {
                        synchronized(this@GameView) {
                            update(dt)
                            render(canvas)
                        }
                    } finally {
                        holder.unlockCanvasAndPost(canvas)
                    }
                }
                if (running) choreographer.postFrameCallback(this)
            }
        }
        choreographer.postFrameCallback(callback)
        Looper.loop()
        synchronized(loopLock) { renderLooper = null }
    }

    private fun update(dt: Float) {
        val isPaused = gameState == GameState.PAUSED
        val speed = min(currentMode.maxSpeed, currentMode.baseSpeed + pipesCleared * 2.2f)

        flashAlpha = max(0f, flashAlpha - dt * 2.8f)
        shakeTime = max(0f, shakeTime - dt)
        scorePopTimer = max(0f, scorePopTimer - dt)

        if (!isPaused) {
            idleTime += dt
            envTime += dt
        }

        // 1. Extended Day -> Noon -> Night cycle
        val cyclePos = (envTime % (TIME_PHASE_DURATION * 3f)) / TIME_PHASE_DURATION
        currentTimePhase = when {
            cyclePos < 1f -> TimePhase.DAY
            cyclePos < 2f -> TimePhase.NOON
            else -> TimePhase.NIGHT
        }
        val tLerp = min(1f, dt * 0.72f)
        dayW += ((if (currentTimePhase == TimePhase.DAY) 1f else 0f) - dayW) * tLerp
        noonW += ((if (currentTimePhase == TimePhase.NOON) 1f else 0f) - noonW) * tLerp
        nightW += ((if (currentTimePhase == TimePhase.NIGHT) 1f else 0f) - nightW) * tLerp

        // 2. Extended Random Weather Cycle (never repeats consecutive weather)
        if (!isPaused) {
            weatherTimer += dt
            if (weatherTimer >= nextWeatherDuration) {
                weatherTimer = 0f
                nextWeatherDuration = 24f + Random.nextFloat() * 12f
                val candidates = WeatherType.entries.filter { it != currentWeather }
                currentWeather = candidates[Random.nextInt(candidates.size)]
            }
        }
        val wLerp = min(1f, dt * 0.62f)
        sunnyW += ((if (currentWeather == WeatherType.SUNNY) 1f else 0f) - sunnyW) * wLerp
        rainW += ((if (currentWeather == WeatherType.RAIN) 1f else 0f) - rainW) * wLerp
        snowW += ((if (currentWeather == WeatherType.SNOW) 1f else 0f) - snowW) * wLerp

        // Move distant birds across the sky.
        if (!isPaused) {
            for (db in distantBirds) {
                db.x -= db.speed * dt
                db.wingPhase += dt * 7.5f
                if (db.x < -40f) {
                    db.x = worldW + 80f + Random.nextFloat() * 240f
                    db.y = 170f + Random.nextFloat() * 130f
                }
            }
        }

        // 4. Precipitation, fireflies & bird natural blink
        if (!isPaused) {
            flapAnim = max(0f, flapAnim - dt * 4.5f)
            blinkTimer -= dt
            if (blinkTimer <= 0f) {
                blinkProgress += dt * 7.5f
                if (blinkProgress >= Math.PI.toFloat()) {
                    blinkProgress = 0f
                    blinkTimer = 2.6f + Random.nextFloat() * 2.2f
                }
            }

            if (rainW > 0.02f) {
                for (d in rainDrops) {
                    d.x -= (190f + speed * 0.25f) * dt
                    d.y += d.speed * dt
                    if (d.y > GROUND_Y) {
                        d.y = -20f
                        d.x = Random.nextFloat() * (worldW + 240f)
                    }
                    if (d.x < -30f) d.x = worldW + 100f
                }
            }
            if (snowW > 0.02f) {
                for (f in snowFlakes) {
                    f.phase += dt * 1.8f
                    f.x += (sin(f.phase) * 32f - speed * 0.14f) * dt
                    f.y += f.speed * dt
                    if (f.y > GROUND_Y) {
                        f.y = -10f
                        f.x = Random.nextFloat() * (worldW + 140f)
                    }
                    if (f.x < -20f) f.x = worldW + 60f
                }
            }
            if (nightW > 0.1f) {
                for (ff in fireflies) {
                    ff.phase += dt * 3.1f
                    ff.x += (ff.vx - speed * 0.12f) * dt
                    ff.y += sin(ff.phase) * 16f * dt
                    if (ff.x < -20f) {
                        ff.x = worldW + Random.nextFloat() * 120f
                        ff.y = GROUND_Y - 30f - Random.nextFloat() * 230f
                    }
                }
            }
        }

        // 5. Seamless non-repeating background & pillar styles
        if (gameState == GameState.PLAYING) {
            bgTimer += dt
            if (bgTimer >= BG_SWITCH_DURATION) {
                bgFade = min(1f, bgFade + dt / BG_FADE_DURATION)
                if (bgFade >= 1f) {
                    bgTimer = 0f
                    advanceBackgroundDeck()
                }
            }

            pillarTimer += dt
            if (pillarTimer >= PILLAR_SWITCH_DURATION) {
                pillarTimer = 0f
                advancePillarDeck()
            }
        }

        // 6. Bird & Pipes
        val birdX = min(worldW * 0.26f, 240f)

        when (gameState) {
            GameState.TITLE_MENU -> {
                skyScroll += currentMode.baseSpeed * 0.22f * dt
                groundScroll += currentMode.baseSpeed * 0.65f * dt
                birdY = 276f + sin(idleTime * 3.4f) * 14f
                birdRot = sin(idleTime * 3.4f) * 0.08f
            }
            GameState.PAUSED -> Unit
            GameState.PLAYING -> {
                skyScroll += speed * 0.34f * dt
                groundScroll += speed * dt

                birdVy += currentMode.gravity * dt
                birdY += birdVy * dt
                birdSquash = max(0f, birdSquash - dt * 5f)
                val targetRot = if (birdVy < 110f) -0.42f else min(1.22f, -0.42f + ((birdVy - 110f) / 680f) * 1.64f)
                birdRot += (targetRot - birdRot) * min(1f, dt * 11f)

                if (pipes.isEmpty()) {
                    spawnPipe(worldW + 120f)
                } else {
                    val last = pipes.last()
                    if (worldW + 120f - last.x >= currentMode.spawnSpacing) {
                        spawnPipe(worldW + 120f)
                    }
                }

                val iter = pipes.iterator()
                while (iter.hasNext()) {
                    val p = iter.next()
                    p.x -= speed * dt
                    p.dripPhase += dt * 2.2f
                    if (p.bobAmplitude > 0f) {
                        p.bobPhase += p.bobSpeed * dt
                    }
                    val gapTop = p.baseGapTop + if (p.bobAmplitude > 0f) sin(p.bobPhase) * p.bobAmplitude else 0f
                    val gapBottom = gapTop + p.gapHeight

                    if (!p.passed && p.x + PILLAR_W * 0.5f < birdX) {
                        p.passed = true
                        pipesCleared++
                        val center = (gapTop + gapBottom) * 0.5f
                        val clean = abs(birdY - center) <= 28f
                        val pts = if (clean) 2 else 1
                        score += pts
                        scorePopTimer = 0.22f
                        if (clean) cleanSwoops++
                        sound.playPoint(clean)
                        popups.add(
                            FloatingPopup(
                                x = birdX + 12f,
                                y = birdY - 36f,
                                vy = -54f,
                                alpha = 1f,
                                text = if (clean) "+2 Clean Swoop!" else "+1",
                                color = if (clean) Color.rgb(253, 224, 71) else Color.WHITE
                            )
                        )
                    }

                    if (p.dewdropActive) {
                        p.dewdropPulse += dt * 4.5f
                        val dx = birdX - (p.x + PILLAR_W * 0.5f)
                        val dy = birdY - ((gapTop + gapBottom) * 0.5f + p.dewdropOffsetY)
                        if (dx * dx + dy * dy <= (BIRD_HIT_R + 16f).pow(2)) {
                            p.dewdropActive = false
                            score += 3
                            scorePopTimer = 0.22f
                            dewdropsCollected++
                            sound.playDewdrop()
                            popups.add(
                                FloatingPopup(
                                    x = p.x + PILLAR_W * 0.5f,
                                    y = birdY - 26f,
                                    vy = -60f,
                                    alpha = 1f,
                                    text = "+3 Dewdrop!",
                                    color = Color.rgb(103, 232, 249)
                                )
                            )
                        }
                    }

                    // Collision vs solid 2.5D pillar cap & shaft
                    if (hitsRect(birdX, birdY, p.x + 15f, -100f, p.x + PILLAR_W - 15f, gapTop - 68f) ||
                        hitsRect(birdX, birdY, p.x + 8f, gapTop - 68f, p.x + PILLAR_W - 8f, gapTop) ||
                        hitsRect(birdX, birdY, p.x + 8f, gapBottom, p.x + PILLAR_W - 8f, gapBottom + 68f) ||
                        hitsRect(birdX, birdY, p.x + 15f, gapBottom + 68f, p.x + PILLAR_W - 15f, GROUND_Y)
                    ) {
                        triggerGameOver()
                        break
                    }

                    if (p.x + PILLAR_W < -40f) {
                        iter.remove()
                    }
                }

                if (birdY + BIRD_HIT_R >= GROUND_Y) {
                    birdY = GROUND_Y - BIRD_HIT_R
                    triggerGameOver()
                } else if (birdY - BIRD_HIT_R < 0f) {
                    birdY = BIRD_HIT_R
                    birdVy = max(0f, birdVy)
                }
            }
            GameState.GAME_OVER -> {
                if (birdY + BIRD_HIT_R < GROUND_Y) {
                    birdVy += 1900f * dt
                    birdY = min(GROUND_Y - BIRD_HIT_R, birdY + birdVy * dt)
                    birdRot = min(1.4f, birdRot + dt * 5.5f)
                } else {
                    deathSceneTime += dt
                }
                gameOverCooldown = max(0f, 2.8f - deathSceneTime)
            }
        }

        if (!isPaused) {
            val pIter = particles.iterator()
            while (pIter.hasNext()) {
                val pt = pIter.next()
                pt.x += pt.vx * dt
                pt.y += pt.vy * dt
                if (pt.isFeather) {
                    pt.vy += 85f * dt
                    pt.vx *= 0.985f.pow(dt * 60f)
                    pt.rot += pt.vRot * dt
                }
                pt.alpha -= dt * (if (pt.isFeather) 1.15f else 2.3f)
                if (pt.alpha <= 0f) pIter.remove()
            }

            val wsIter = wisps.iterator()
            while (wsIter.hasNext()) {
                val ws = wsIter.next()
                ws.x += ws.vx * dt
                ws.alpha -= dt * 2.4f
                if (ws.alpha <= 0f) wsIter.remove()
            }

            val popIter = popups.iterator()
            while (popIter.hasNext()) {
                val pop = popIter.next()
                pop.y += pop.vy * dt
                pop.alpha -= dt * 1.3f
                if (pop.alpha <= 0f) popIter.remove()
            }
        }
    }

    private fun hitsRect(cx: Float, cy: Float, x1: Float, y1: Float, x2: Float, y2: Float): Boolean {
        val closestX = cx.coerceIn(x1, x2)
        val closestY = cy.coerceIn(y1, y2)
        val dx = cx - closestX
        val dy = cy - closestY
        return dx * dx + dy * dy < BIRD_HIT_R * BIRD_HIT_R
    }

    private fun triggerGameOver() {
        if (gameState == GameState.GAME_OVER) return
        gameState = GameState.GAME_OVER
        gameOverCooldown = 2.8f
        deathSceneTime = 0f
        birdVy = max(0f, birdVy)
        flashAlpha = 0.72f
        shakeTime = 0.28f
        sound.playCrash()
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)

        val birdX = min(worldW * 0.26f, 240f)
        repeat(10) { i ->
            val ang = (Math.PI.toFloat() * 2f * i) / 10f
            particles.add(
                Particle(
                    x = birdX,
                    y = birdY,
                    vx = cos(ang) * (90f + Random.nextFloat() * 80f),
                    vy = sin(ang) * (90f + Random.nextFloat() * 80f) - 40f,
                    rot = Random.nextFloat() * 6.28f,
                    vRot = (Random.nextFloat() - 0.5f) * 10f,
                    radius = 5f + Random.nextFloat() * 3f,
                    alpha = 1f,
                    color = if (i % 2 == 0) Color.rgb(253, 224, 71) else Color.WHITE,
                    isFeather = true
                )
            )
        }

        val currentBest = bestScores[currentMode] ?: 0
        if (score > currentBest) {
            isNewBestRun = true
            bestScores[currentMode] = score
            prefs.edit().putInt(KEY_BEST_PREFIX + currentMode.id, score).apply()
        }
    }

    private fun render(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        canvas.save()
        canvas.scale(scaleToScreen, scaleToScreen)

        if (shakeTime > 0f) {
            val mag = shakeTime * 20f
            canvas.translate((Random.nextFloat() - 0.5f) * mag, (Random.nextFloat() - 0.5f) * mag)
        }

        val bgCurr = backgrounds[currentBgIdx]
        val bgNext = backgrounds[nextBgIdx]
        val skyFade = smoothstep(bgFade)
        val groundFade = smoothstep(max(0f, (bgFade - 0.12f) / 0.88f))

        // 1. Seamless Horizontal Ping-Pong Sky & Hills Layer (y: 0..GROUND_Y)
        drawSeamlessStrip(canvas, bgCurr, 0, GROUND_Y.toInt(), skyScroll, 255)
        if (skyFade > 0.005f) {
            drawSeamlessStrip(canvas, bgNext, 0, GROUND_Y.toInt(), skyScroll, (skyFade * 255).toInt().coerceIn(0, 255))
            val mistPeak = sin(skyFade * Math.PI.toFloat())
            if (mistPeak > 0.02f) {
                paint.shader = LinearGradient(
                    0f, GROUND_Y - 260f, 0f, GROUND_Y,
                    Color.argb(0, 241, 245, 249),
                    Color.argb((56 * mistPeak).toInt().coerceIn(0, 255), 241, 245, 249),
                    Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, GROUND_Y - 260f, worldW, GROUND_Y, paint)
                paint.shader = null
            }
        }

        // Distant gliding meadow birds during Day/Noon
        if (nightW < 0.7f) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.8f
            paint.strokeCap = Paint.Cap.ROUND
            paint.color = Color.argb((105 * (1f - nightW)).toInt().coerceIn(0, 255), 30, 41, 59)
            for (db in distantBirds) {
                val flapY = sin(db.wingPhase) * 3.5f * db.scale
                canvas.drawLine(db.x - 8f * db.scale, db.y + flapY, db.x, db.y, paint)
                canvas.drawLine(db.x, db.y, db.x + 8f * db.scale, db.y + flapY, paint)
            }
            paint.style = Paint.Style.FILL
        }

        // 2. Time-of-Day Sky Tint + Sun/Moon + Drifting Clouds
        if (noonW > 0.01f) {
            paint.color = Color.argb((66 * noonW).toInt(), 255, 200, 80)
            canvas.drawRect(0f, 0f, worldW, GROUND_Y, paint)
        }
        if (nightW > 0.01f) {
            paint.color = Color.argb((168 * nightW).toInt(), 10, 16, 44)
            canvas.drawRect(0f, 0f, worldW, GROUND_Y, paint)
            for (s in stars) {
                val tw = 0.45f + 0.55f * sin(idleTime * 2.5f + s.third)
                paint.color = Color.argb((220 * nightW * tw).toInt(), 241, 245, 249)
                canvas.drawCircle(s.first * worldW, s.second * GROUND_Y, 2f, paint)
            }
            paint.color = Color.argb((240 * nightW).toInt(), 248, 250, 252)
            canvas.drawCircle(worldW * 0.78f, 96f, 22f, paint)
        }

        val sunVis = (dayW + noonW).coerceIn(0f, 1f)
        if (sunVis > 0.02f) {
            val sunX = worldW * (0.74f - noonW * 0.22f)
            val sunY = 104f - noonW * 32f
            val sunDim = (1f - 0.72f * rainW) * (1f - 0.35f * snowW)
            // Corona: soft halo, faint streamers and a rising glare.
            canvas.save()
            canvas.translate(sunX, sunY)
            val vis = (sunVis * sunDim).coerceIn(0f, 1f)
            paint.shader = sunHalo
            paint.color = Color.WHITE
            paint.alpha = (225 * vis).toInt().coerceIn(0, 255)
            canvas.drawCircle(0f, 0f, 138f, paint)
            paint.shader = sunCorona
            paint.alpha = (190 * vis).toInt().coerceIn(0, 255)
            canvas.drawCircle(0f, 0f, 74f, paint)
            paint.shader = null

            // Photosphere turning slowly, with limb darkening.
            canvas.save()
            canvas.rotate(idleTime * 1.6f)
            paint.shader = sunCore
            paint.color = Color.WHITE
            paint.alpha = (255 * vis).toInt().coerceIn(0, 255)
            canvas.drawCircle(0f, 0f, 31f, paint)
            paint.shader = null
            // Granulation cells and a pair of sunspots.
            paint.color = Color.argb((26 * vis).toInt().coerceIn(0, 255), 214, 96, 18)
            for (i in sunSpots.indices) {
                val s = sunSpots[i]
                canvas.drawCircle(s.first, s.second, s.third, paint)
            }
            paint.color = Color.argb((34 * vis).toInt().coerceIn(0, 255), 255, 250, 214)
            val granule = 9f
            for (i in 0..15) {
                val a = (i * 0.3927f) + 0.2f
                val r = 6f + (i % 7) * 3.1f
                canvas.drawCircle(cos(a) * r, sin(a) * r, granule * (0.6f + (i % 3) * 0.16f), paint)
            }
            canvas.restore()

            // Outer rim light gives the disc a crisp photographic edge.
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.6f
            paint.color = Color.argb((150 * vis).toInt().coerceIn(0, 255), 255, 244, 206)
            canvas.drawCircle(0f, 0f, 31f, paint)
            paint.style = Paint.Style.FILL
            paint.alpha = 255
            canvas.restore()
        }

        // Weather atmosphere
        if (rainW > 0.01f) {
            paint.shader = weatherHaze
            paint.color = Color.WHITE
            paint.alpha = (255 * rainW).toInt().coerceIn(0, 255)
            canvas.drawRect(0f, 0f, worldW, GROUND_Y, paint)
            paint.shader = null
            paint.alpha = 255
        }
        if (snowW > 0.01f) {
            paint.shader = snowHaze
            paint.color = Color.WHITE
            paint.alpha = (255 * snowW).toInt().coerceIn(0, 255)
            canvas.drawRect(0f, 0f, worldW, GROUND_Y, paint)
            paint.shader = null
            paint.alpha = 255
        }

        // 3. Solid Closed 2.5D Pillars (NO inner section visible) with Weather & Time Integration
        val darkness = 1f - nightW * 0.45f - rainW * 0.16f
        val tintKey = ((darkness * 100).toInt() shl 16) or ((noonW * 100).toInt() shl 8) or (nightW * 100).toInt()
        if (tintKey != lastTint) {
            colorMatrix.setScale(darkness + noonW * 0.08f, darkness + noonW * 0.02f, darkness + nightW * 0.16f, 1f)
            tintLayerPaint.colorFilter = ColorMatrixColorFilter(colorMatrix)
            lastTint = tintKey
        }

        for (p in pipes) {
            val bmp = pillars[p.pillarIndex]
            val gapTop = p.baseGapTop + if (p.bobAmplitude > 0f) sin(p.bobPhase) * p.bobAmplitude else 0f
            val gapBottom = gapTop + p.gapHeight

            tmpSrc.set(0, 0, bmp.width, bmp.height)

            // Top pillar (flipped vertically so solid cap faces down at gapTop)
            canvas.save()
            canvas.translate(p.x, gapTop)
            canvas.scale(1f, -1f)
            tmpDst.set(0f, 0f, PILLAR_W, bmp.height.toFloat())
            canvas.drawBitmap(bmp, tmpSrc, tmpDst, tintLayerPaint)
            canvas.restore()

            // Bottom pillar (upright so solid cap faces up at gapBottom)
            tmpDst.set(p.x, gapBottom, p.x + PILLAR_W, gapBottom + bmp.height.toFloat())
            canvas.drawBitmap(bmp, tmpSrc, tmpDst, tintLayerPaint)

            // Opening treatment: two soft occlusion bands inside the gap plus a lit
            // lip on each cap. Purely cosmetic; collision uses the same gap values.
            canvas.save()
            canvas.translate(p.x, 0f)
            paint.shader = null
            paint.alpha = ((1f - nightW * 0.55f) * 90f).toInt().coerceIn(0, 255)
            paint.color = Color.rgb(18, 12, 8)
            canvas.drawRect(4f, gapTop - 13f, PILLAR_W - 4f, gapTop, paint)
            canvas.drawRect(4f, gapBottom, PILLAR_W - 4f, gapBottom + 13f, paint)
            paint.alpha = ((1f - nightW * 0.55f) * 48f).toInt().coerceIn(0, 255)
            canvas.drawRect(4f, gapTop - 24f, PILLAR_W - 4f, gapTop - 13f, paint)
            canvas.drawRect(4f, gapBottom + 13f, PILLAR_W - 4f, gapBottom + 24f, paint)

            paint.shader = pillarRimLight
            paint.color = Color.WHITE
            paint.alpha = ((1f - nightW * 0.8f) * 200f).toInt().coerceIn(0, 255)
            paint.strokeWidth = 1.8f
            canvas.drawLine(3f, gapTop - 1f, PILLAR_W - 3f, gapTop - 1f, paint)
            canvas.drawLine(3f, gapBottom + 1f, PILLAR_W - 3f, gapBottom + 1f, paint)
            paint.strokeWidth = 1f
            paint.alpha = ((1f - nightW * 0.8f) * 90f).toInt().coerceIn(0, 255)
            canvas.drawLine(3f, gapTop - 3.4f, PILLAR_W - 3f, gapTop - 3.4f, paint)
            canvas.drawLine(3f, gapBottom + 3.4f, PILLAR_W - 3f, gapBottom + 3.4f, paint)
            paint.shader = null
            paint.alpha = 255
            canvas.restore()

            if (snowW > 0.05f) {
                paint.color = Color.argb((245 * snowW).toInt(), 248, 250, 252)
                tmpDst.set(p.x + 8f, gapBottom + 2f, p.x + PILLAR_W - 8f, gapBottom + 12f)
                canvas.drawRoundRect(tmpDst, 10f, 10f, paint)
            }

            if (rainW > 0.08f) {
                paint.color = Color.argb((210 * rainW).toInt(), 186, 230, 253)
                for (d in 0..2) {
                    val cyc = (p.dripPhase + d * 1.9f) % 3f
                    val dy = gapTop + cyc * 28f
                    if (dy < gapBottom - 8f) {
                        canvas.drawCircle(p.x + 22f + d * 32f, dy, 3f, paint)
                    }
                }
            }

            if (p.dewdropActive) {
                val dx = p.x + PILLAR_W * 0.5f
                val dy = (gapTop + gapBottom) * 0.5f + p.dewdropOffsetY
                val sc = 1f + sin(p.dewdropPulse) * 0.1f
                paint.color = Color.argb(90, 253, 224, 71)
                canvas.drawCircle(dx, dy, 16f * sc, paint)
                paint.color = Color.rgb(250, 204, 21)
                canvas.drawCircle(dx, dy, 10f * sc, paint)
            }
        }

        // Nighttime fireflies above the meadow grass
        if (nightW > 0.1f) {
            for (ff in fireflies) {
                val glow = 0.4f + 0.6f * sin(ff.phase * 1.6f)
                paint.color = Color.argb((nightW * glow * 215f).toInt().coerceIn(0, 255), 217, 249, 157)
                canvas.drawCircle(ff.x, ff.y, 2.6f, paint)
            }
        }

        // 4. Seamless Horizontal Ping-Pong Foreground Ground Strip
        drawSeamlessStrip(canvas, bgCurr, GROUND_Y.toInt(), GROUND_H.toInt(), groundScroll, 255)
        if (groundFade > 0.005f) {
            drawSeamlessStrip(canvas, bgNext, GROUND_Y.toInt(), GROUND_H.toInt(), groundScroll, (groundFade * 255).toInt().coerceIn(0, 255))
        }
        val groundDark = (nightW * 0.52f + rainW * 0.2f).coerceIn(0f, 0.75f)
        if (groundDark > 0.02f) {
            paint.color = Color.argb((255 * groundDark).toInt(), 10, 16, 36)
            canvas.drawRect(0f, GROUND_Y, worldW, WORLD_H, paint)
        }
        if (snowW > 0.05f) {
            paint.color = Color.argb((210 * snowW).toInt(), 241, 245, 249)
            canvas.drawRect(0f, GROUND_Y + 2f, worldW, GROUND_Y + 12f, paint)
        }

        // Dynamic Altitude Ground Shadow directly underneath the bird
        val birdX = min(worldW * 0.26f, 240f)
        val heightRatio = ((GROUND_Y - birdY) / 520f).coerceIn(0f, 1f)
        val shadowAlpha = (0.34f - heightRatio * 0.22f) * (1f - nightW * 0.4f)
        if (shadowAlpha > 0.02f) {
            val shadowW = 30f - heightRatio * 14f
            val shadowH = 7f - heightRatio * 3f
            paint.color = Color.argb((shadowAlpha * 255).toInt().coerceIn(0, 255), 10, 20, 15)
            tmpDst.set(birdX - shadowW, GROUND_Y + 10f - shadowH, birdX + shadowW, GROUND_Y + 10f + shadowH)
            canvas.drawOval(tmpDst, paint)
        }

        // 5. Wind Wisps & Tumbling Feather Particles
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.2f
        paint.strokeCap = Paint.Cap.ROUND
        for (ws in wisps) {
            paint.color = Color.argb((ws.alpha.coerceIn(0f, 1f) * 255).toInt(), 255, 255, 255)
            canvas.drawLine(ws.x, ws.y, ws.x - ws.len, ws.y + 4f, paint)
        }
        paint.style = Paint.Style.FILL

        for (pt in particles) {
            canvas.save()
            canvas.translate(pt.x, pt.y)
            paint.color = pt.color
            paint.alpha = (pt.alpha.coerceIn(0f, 1f) * 255).toInt()
            if (pt.isFeather) {
                canvas.rotate(Math.toDegrees(pt.rot.toDouble()).toFloat())
                tmpDst.set(-pt.radius * 1.35f, -pt.radius * 0.55f, pt.radius * 1.35f, pt.radius * 0.55f)
                canvas.drawOval(tmpDst, paint)
            } else {
                canvas.drawCircle(0f, 0f, pt.radius, paint)
            }
            canvas.restore()
        }
        paint.alpha = 255

        // 6. Resolution-independent bird and the playful crash sequence.
        if (gameState != GameState.GAME_OVER || deathSceneTime < 1.65f) {
            canvas.save()
            canvas.translate(birdX, birdY)
            canvas.rotate(Math.toDegrees(birdRot.toDouble()).toFloat())
            val breath = 1f + sin(idleTime * 5.2f) * 0.022f
            val wingBeat = if (flapAnim > 0f) sin(flapAnim * Math.PI.toFloat() * 3f) * 0.09f else 0f
            canvas.scale((1f + birdSquash * 0.14f - wingBeat) * breath, (1f - birdSquash * 0.12f + wingBeat) * breath)
            drawBird(canvas)
            canvas.restore()
        }
        if (gameState == GameState.GAME_OVER && deathSceneTime > 0f) drawCat(canvas, birdX)

        // 7. Foreground Precipitation (Rain Streaks & Snowflakes)
        if (rainW > 0.02f) {
            paint.strokeCap = Paint.Cap.ROUND
            for (d in rainDrops) {
                if (d.x < -20f || d.x > worldW + 20f) continue
                paint.strokeWidth = 0.5f + d.size * 0.045f
                paint.color = Color.argb((rainW * (45f + d.size * 3f)).toInt().coerceIn(0, 255), 216, 231, 239)
                canvas.drawLine(d.x, d.y, d.x - d.size * 0.28f, d.y + d.size, paint)
            }
        }
        if (snowW > 0.02f) {
            for (f in snowFlakes) {
                if (f.x < -10f || f.x > worldW + 10f) continue
                paint.color = Color.argb((snowW * 55f).toInt(), 225, 239, 255)
                canvas.drawCircle(f.x, f.y, f.size * 1.55f, paint)
                paint.color = Color.argb((snowW * (120f + f.size * 20f)).toInt().coerceIn(0, 255), 255, 255, 255)
                canvas.drawCircle(f.x, f.y, f.size * 0.55f, paint)
            }
        }

        // 8. Popups, Live Score HUD & Native Controls
        for (pop in popups) {
            strokeTextPaint.apply {
                textAlign = Paint.Align.CENTER
                textSize = 20f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                style = Paint.Style.STROKE
                strokeWidth = 4.5f
                color = Color.argb((220 * pop.alpha).toInt(), 31, 20, 8)
            }
            textPaint.apply {
                textAlign = Paint.Align.CENTER
                textSize = 20f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                color = pop.color
                alpha = (255 * pop.alpha).toInt()
            }
            canvas.drawText(pop.text, pop.x, pop.y, strokeTextPaint)
            canvas.drawText(pop.text, pop.x, pop.y, textPaint)
        }

        drawTopHudControls(canvas)

        when (gameState) {
            GameState.PLAYING -> {
                val popScale = 1f + sin((scorePopTimer / 0.22f).coerceIn(0f, 1f) * Math.PI.toFloat()) * 0.18f
                canvas.save()
                canvas.translate(worldW * 0.5f, 94f)
                canvas.scale(popScale, popScale)
                strokeTextPaint.apply {
                    textAlign = Paint.Align.CENTER
                    textSize = 58f
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    style = Paint.Style.STROKE
                    strokeWidth = 7f
                    color = Color.argb(235, 31, 20, 8)
                }
                textPaint.apply {
                    textAlign = Paint.Align.CENTER
                    textSize = 58f
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    color = Color.rgb(254, 243, 199)
                    alpha = 255
                }
                canvas.drawText(score.toString(), 0f, 0f, strokeTextPaint)
                canvas.drawText(score.toString(), 0f, 0f, textPaint)
                canvas.restore()

                val bestVal = max(bestScores[currentMode] ?: 0, score)
                val info = "${currentTimePhase.label} · ${currentWeather.label} · Best $bestVal"
                strokeTextPaint.apply {
                    textAlign = Paint.Align.CENTER
                    textSize = 14f
                    strokeWidth = 3.5f
                    color = Color.argb(210, 12, 24, 16)
                }
                textPaint.apply {
                    textAlign = Paint.Align.CENTER
                    textSize = 14f
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    color = Color.rgb(224, 242, 254)
                    alpha = 255
                }
                canvas.drawText(info, worldW * 0.5f, 120f, strokeTextPaint)
                canvas.drawText(info, worldW * 0.5f, 120f, textPaint)
            }
            GameState.TITLE_MENU -> drawTitleCard(canvas)
            GameState.PAUSED -> drawPausedCard(canvas)
            GameState.GAME_OVER -> if (gameOverCooldown <= 0f) drawGameOverCard(canvas)
        }

        if (flashAlpha > 0f) {
            paint.color = Color.argb((flashAlpha.coerceIn(0f, 1f) * 255).toInt(), 255, 255, 255)
            canvas.drawRect(0f, 0f, worldW, WORLD_H, paint)
        }

        canvas.restore()
    }

    private fun drawBird(canvas: Canvas) {
        paint.style = Paint.Style.FILL
        paint.strokeCap = Paint.Cap.ROUND

        // Three tapered tail vanes fanned behind the body.
        for (i in 0..2) {
            val spread = -1f + i
            birdPath.reset()
            birdPath.moveTo(-14f, 6f + spread * 3f)
            birdPath.lineTo(-35f - i * 3f, -2f + spread * 11f)
            birdPath.lineTo(-31f - i * 2f, 10f + spread * 6f)
            birdPath.close()
            paint.color = if (i == 1) Color.rgb(198, 133, 63) else Color.rgb(150, 90, 40)
            canvas.drawPath(birdPath, paint)
        }

        // Body mass, breast bounce light and head volume.
        paint.shader = birdBodyShader
        paint.color = Color.WHITE
        canvas.drawOval(-25f, -23f, 28f, 27f, paint)
        paint.shader = null
        paint.color = Color.argb(120, 255, 231, 180)
        canvas.drawOval(-12f, 0f, 23f, 24f, paint)
        paint.shader = birdHeadShader
        canvas.drawOval(2f, -25f, 34f, 2f, paint)
        paint.shader = null
        paint.color = Color.argb(90, 255, 245, 218)
        canvas.drawOval(-16f, -21f, 8f, -4f, paint)

        // Crown feathers.
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.2f
        paint.color = Color.rgb(203, 139, 67)
        canvas.drawLine(9f, -22f, 5f, -30f, paint)
        canvas.drawLine(15f, -23f, 13f, -31f, paint)
        paint.style = Paint.Style.FILL

        // Wing: coverts, scalloped barbs and trailing flight feathers.
        paint.color = Color.WHITE
        paint.shader = birdWingShader
        canvas.save()
        canvas.rotate(-18f - flapAnim * 20f, -11f, 3f)
        canvas.drawOval(-25f, -8f, 1f, 17f, paint)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.1f
        paint.color = Color.argb(120, 84, 51, 30)
        for (i in 0..3) {
            val y = -4f + i * 4f
            canvas.drawArc(-23f, y - 3f, -6f, y + 8f, 205f, 105f, false, paint)
        }
        paint.color = Color.argb(185, 255, 226, 170)
        for (i in 0..3) {
            val y = -5f + i * 4f
            canvas.drawArc(-24f, y - 3f, -4f, y + 8f, 20f, 100f, false, paint)
        }
        paint.color = Color.argb(175, 120, 74, 39)
        for (i in 0..2) {
            canvas.drawLine(-4f, -2f + i * 3.4f, 3f + i * 1.6f, 3f + i * 3.4f, paint)
        }
        paint.style = Paint.Style.FILL
        canvas.restore()

        // Eye whites.
        paint.color = Color.rgb(255, 250, 236)
        canvas.drawCircle(12f, -11f, 9.6f, paint)
        canvas.drawCircle(27f, -10f, 7.2f, paint)

        // Irises with a warm inner ring and a hard catchlight.
        paint.color = Color.rgb(63, 43, 31)
        canvas.drawCircle(13.4f, -10f, 4.3f, paint)
        canvas.drawCircle(28.4f, -9.2f, 3.2f, paint)
        paint.color = Color.rgb(158, 110, 60)
        canvas.drawCircle(12.6f, -10.6f, 1.5f, paint)
        paint.color = Color.WHITE
        canvas.drawCircle(15.2f, -12.4f, 1.7f, paint)
        canvas.drawCircle(29.6f, -10.7f, 1.1f, paint)

        // Upper lid shadow keeps the eyes from reading as flat discs.
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.4f
        paint.color = Color.argb(150, 148, 90, 40)
        canvas.drawArc(2.6f, -20.6f, 21.4f, -1.4f, 196f, 148f, false, paint)
        canvas.drawArc(20f, -17.2f, 34f, -2.8f, 196f, 150f, false, paint)
        paint.style = Paint.Style.FILL

        // Beak: lit upper mandible over a shaded lower one, with a nostril.
        paint.color = Color.rgb(244, 143, 41)
        birdPath.reset()
        birdPath.moveTo(24f, -1f)
        birdPath.quadTo(36f, -4f, 39f, 4f)
        birdPath.quadTo(34f, 6f, 25f, 5f)
        birdPath.close()
        canvas.drawPath(birdPath, paint)
        paint.color = Color.rgb(196, 92, 26)
        birdPath.reset()
        birdPath.moveTo(25f, 5f)
        birdPath.quadTo(34f, 6f, 39f, 4f)
        birdPath.quadTo(33f, 12f, 24f, 9f)
        birdPath.close()
        canvas.drawPath(birdPath, paint)
        paint.color = Color.argb(120, 255, 214, 150)
        canvas.drawOval(27f, 0f, 37f, 3f, paint)
        paint.color = Color.argb(140, 120, 58, 16)
        canvas.drawCircle(28f, 1.5f, 0.9f, paint)

        // Tortoiseshell glasses: outer rim, warm inner rim, lens tint and glint.
        val leftL = 2.2f
        val leftT = -21.2f
        val leftR = 21.8f
        val leftB = -1.4f
        val rightL = 19.6f
        val rightT = -17.8f
        val rightR = 34.4f
        val rightB = -2.2f
        paint.color = Color.argb(46, 226, 244, 255)
        canvas.drawOval(leftL, leftT, leftR, leftB, paint)
        canvas.drawOval(rightL, rightT, rightR, rightB, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 4.2f
        paint.color = Color.rgb(92, 44, 30)
        canvas.drawOval(leftL, leftT, leftR, leftB, paint)
        canvas.drawOval(rightL, rightT, rightR, rightB, paint)
        paint.strokeWidth = 1.6f
        paint.color = Color.rgb(178, 104, 62)
        canvas.drawOval(leftL, leftT, leftR, leftB, paint)
        canvas.drawOval(rightL, rightT, rightR, rightB, paint)
        paint.strokeWidth = 2.6f
        paint.color = Color.rgb(92, 44, 30)
        canvas.drawLine(leftR - 1f, -11.4f, rightL + 1f, -11f, paint)
        canvas.drawLine(leftL + 1f, -11.2f, -7f, -13.4f, paint)
        paint.strokeWidth = 1.2f
        paint.color = Color.argb(215, 255, 255, 255)
        canvas.drawArc(leftL + 3f, leftT + 3f, leftR - 3f, leftB - 3f, 196f, 44f, false, paint)
        canvas.drawArc(rightL + 2.5f, rightT + 2.5f, rightR - 2.5f, rightB - 2.5f, 198f, 40f, false, paint)
        paint.style = Paint.Style.FILL
    }


    private fun drawCat(canvas: Canvas, birdX: Float) {
        val approach = smoothstep((deathSceneTime / 1.1f).coerceIn(0f, 1f))
        val x = worldW + 70f + (birdX + 35f - worldW - 70f) * approach
        val chew = if (deathSceneTime > 1.1f) sin(deathSceneTime * 15f) * 2.6f else 0f
        val lunge = smoothstep(((deathSceneTime - 0.7f) / 0.5f).coerceIn(0f, 1f)) * 4f
        canvas.save()
        canvas.translate(x - lunge, GROUND_Y - 6f)

        // Contact shadow anchors the cat to the grass.
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(72, 12, 20, 14)
        canvas.drawOval(-30f, -5f, 46f, 4f, paint)

        // Tail sweeping out behind the haunch.
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = 7.5f
        paint.color = Color.rgb(148, 102, 66)
        canvas.drawArc(-2f, -44f, 58f, 12f, -10f, 172f, false, paint)
        paint.strokeWidth = 1.4f
        paint.color = Color.argb(120, 90, 60, 40)
        for (i in 0..4) {
            val a = Math.toRadians((-6f + i * 9f).toDouble()).toFloat()
            val px = 28f + cos(a) * 28f
            val py = -16f + sin(a) * 28f
            canvas.drawLine(px, py, px + 4f, py - 5f, paint)
        }
        paint.style = Paint.Style.FILL

        // Seated body and haunch.
        paint.shader = catFurShader
        paint.color = Color.WHITE
        canvas.drawOval(-9f, -42f, 41f, 3f, paint)
        paint.shader = null
        paint.color = Color.argb(70, 60, 40, 28)
        canvas.drawOval(-4f, -34f, 38f, -2f, paint)

        // Chest ruff and front legs with pale paws.
        paint.color = Color.rgb(248, 231, 206)
        canvas.drawOval(-24f, -35f, -1f, -3f, paint)
        paint.color = Color.rgb(212, 166, 120)
        canvas.drawRoundRect(-15f, -19f, -3f, -1f, 6f, 6f, paint)
        canvas.drawRoundRect(-3f, -18f, 9f, -1f, 6f, 6f, paint)
        paint.color = Color.rgb(250, 236, 214)
        canvas.drawOval(-16f, -7f, -1f, 1f, paint)
        canvas.drawOval(-4f, -6f, 11f, 2f, paint)
        paint.color = Color.argb(150, 120, 84, 58)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.1f
        canvas.drawLine(-11f, -5f, -11f, -1.5f, paint)
        canvas.drawLine(2f, -4f, 2f, -0.5f, paint)
        paint.style = Paint.Style.FILL

        // Head, cheeks and muzzle.
        paint.shader = catFaceShader
        paint.color = Color.WHITE
        canvas.drawOval(-39f, -69f + chew, 7f, -21f + chew, paint)
        paint.shader = null
        paint.color = Color.rgb(232, 199, 165)
        canvas.drawOval(-35f, -38f + chew, -6f, -21f + chew, paint)

        // Ears with pink inner shells.
        paint.color = Color.rgb(186, 137, 96)
        birdPath.reset()
        birdPath.moveTo(-36f, -62f + chew)
        birdPath.lineTo(-33f, -80f + chew)
        birdPath.lineTo(-19f, -66f + chew)
        birdPath.close()
        canvas.drawPath(birdPath, paint)
        birdPath.reset()
        birdPath.moveTo(-6f, -65f + chew)
        birdPath.lineTo(-8f, -82f + chew)
        birdPath.lineTo(-21f, -66f + chew)
        birdPath.close()
        canvas.drawPath(birdPath, paint)
        paint.color = Color.rgb(206, 138, 140)
        birdPath.reset()
        birdPath.moveTo(-33f, -64f + chew)
        birdPath.lineTo(-31f, -75f + chew)
        birdPath.lineTo(-23f, -66f + chew)
        birdPath.close()
        canvas.drawPath(birdPath, paint)
        birdPath.reset()
        birdPath.moveTo(-9f, -66f + chew)
        birdPath.lineTo(-10f, -77f + chew)
        birdPath.lineTo(-19f, -66f + chew)
        birdPath.close()
        canvas.drawPath(birdPath, paint)

        // Tabby forehead stripes and cheek ruffs.
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = 1.9f
        paint.color = Color.argb(115, 88, 58, 38)
        canvas.drawLine(-26f, -70f + chew, -24f, -62f + chew, paint)
        canvas.drawLine(-20f, -71f + chew, -19f, -63f + chew, paint)
        canvas.drawLine(-14f, -70f + chew, -15f, -62f + chew, paint)
        paint.strokeWidth = 1.5f
        canvas.drawLine(-38f, -46f + chew, -46f, -43f + chew, paint)
        canvas.drawLine(-38f, -40f + chew, -46f, -35f + chew, paint)

        // Eyes: amber discs, vertical pupils and catchlights.
        paint.style = Paint.Style.FILL
        paint.color = Color.rgb(250, 244, 214)
        canvas.drawOval(-34f, -54f + chew, -23f, -42f + chew, paint)
        canvas.drawOval(-16f, -54f + chew, -5f, -42f + chew, paint)
        paint.color = Color.rgb(166, 198, 108)
        canvas.drawOval(-32f, -52f + chew, -25f, -44f + chew, paint)
        canvas.drawOval(-14f, -52f + chew, -7f, -44f + chew, paint)
        paint.color = Color.rgb(36, 26, 20)
        canvas.drawOval(-29.2f, -52f + chew, -27.6f, -44f + chew, paint)
        canvas.drawOval(-11.2f, -52f + chew, -9.6f, -44f + chew, paint)
        paint.color = Color.WHITE
        canvas.drawCircle(-31f, -50.5f + chew, 1.3f, paint)
        canvas.drawCircle(-13f, -50.5f + chew, 1.1f, paint)

        // Nose and mouth.
        paint.color = Color.rgb(198, 122, 116)
        birdPath.reset()
        birdPath.moveTo(-25f, -31f + chew)
        birdPath.lineTo(-19f, -31f + chew)
        birdPath.lineTo(-22f, -27.5f + chew)
        birdPath.close()
        canvas.drawPath(birdPath, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.3f
        paint.color = Color.argb(170, 92, 60, 42)
        canvas.drawLine(-22f, -27.5f + chew, -22f, -25f + chew, paint)
        canvas.drawArc(-28f, -28f + chew, -22f, -23f + chew, 10f, 60f, false, paint)
        canvas.drawArc(-22f, -28f + chew, -16f, -23f + chew, 110f, 60f, false, paint)

        // Whiskers.
        paint.strokeWidth = 0.9f
        paint.color = Color.argb(150, 255, 250, 240)
        canvas.drawLine(-34f, -29f + chew, -50f, -33f + chew, paint)
        canvas.drawLine(-34f, -27f + chew, -51f, -27f + chew, paint)
        canvas.drawLine(-10f, -29f + chew, 6f, -33f + chew, paint)
        canvas.drawLine(-10f, -27f + chew, 7f, -27f + chew, paint)
        paint.style = Paint.Style.FILL
        canvas.restore()
    }


    private fun drawTopHudControls(canvas: Canvas) {
        // Sound Mute / Unmute button
        drawHudIconButton(canvas, muteBtnRect) { cx, cy ->
            paint.color = if (sound.isMuted) Color.rgb(167, 243, 208) else Color.rgb(253, 230, 138)
            paint.style = Paint.Style.FILL
            canvas.drawRect(cx - 8f, cy - 4f, cx - 3f, cy + 4f, paint)
            val path = Path().apply {
                moveTo(cx - 3f, cy - 4f)
                lineTo(cx + 4f, cy - 9f)
                lineTo(cx + 4f, cy + 9f)
                lineTo(cx - 3f, cy + 4f)
                close()
            }
            canvas.drawPath(path, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f
            if (sound.isMuted) {
                paint.color = Color.rgb(252, 165, 165)
                canvas.drawLine(cx + 6f, cy - 5f, cx + 11f, cy + 5f, paint)
                canvas.drawLine(cx + 11f, cy - 5f, cx + 6f, cy + 5f, paint)
            } else {
                canvas.drawArc(cx + 2f, cy - 6f, cx + 10f, cy + 6f, -55f, 110f, false, paint)
            }
            paint.style = Paint.Style.FILL
        }

        if (gameState == GameState.PLAYING || gameState == GameState.PAUSED) {
            drawHudIconButton(canvas, pauseBtnRect) { cx, cy ->
                paint.color = Color.rgb(253, 230, 138)
                paint.style = Paint.Style.FILL
                if (gameState == GameState.PAUSED) {
                    val tri = Path().apply {
                        moveTo(cx - 4f, cy - 7f)
                        lineTo(cx + 8f, cy)
                        lineTo(cx - 4f, cy + 7f)
                        close()
                    }
                    canvas.drawPath(tri, paint)
                } else {
                    canvas.drawRoundRect(cx - 6f, cy - 7f, cx - 1.5f, cy + 7f, 2f, 2f, paint)
                    canvas.drawRoundRect(cx + 1.5f, cy - 7f, cx + 6f, cy + 7f, 2f, 2f, paint)
                }
            }
        }
    }

    private inline fun drawHudIconButton(canvas: Canvas, rect: RectF, iconDrawer: (Float, Float) -> Unit) {
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(215, 19, 58, 39)
        canvas.drawRoundRect(rect, 12f, 12f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f
        paint.color = Color.argb(170, 252, 211, 77)
        canvas.drawRoundRect(rect, 12f, 12f, paint)
        paint.style = Paint.Style.FILL
        iconDrawer(rect.centerX(), rect.centerY())
    }

    private fun drawTitleCard(canvas: Canvas) {
        val cardW = min(worldW - 28f, 352f)
        val cardH = 264f
        val left = (worldW - cardW) * 0.5f
        val top = 368f
        drawPanelFrame(canvas, left, top, cardW, cardH)

        drawOutlinedTitle(canvas, "Meadow Flap 2.5D", worldW * 0.5f, top + 48f, 28f)

        val best = bestScores[currentMode] ?: 0
        textPaint.apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            color = Color.rgb(209, 250, 229)
            textSize = 14f
        }
        canvas.drawText("Select Mode · Best $best", worldW * 0.5f, top + 78f, textPaint)

        // 3 Arcade Mode Tabs
        val tabsTop = top + 96f
        val tabsH = 44f
        val pad = 16f
        val gap = 8f
        val tabW = (cardW - pad * 2f - gap * 2f) / 3f

        paint.color = Color.argb(200, 9, 28, 18)
        tmpDst.set(left + pad - 4f, tabsTop - 4f, left + cardW - pad + 4f, tabsTop + tabsH + 4f)
        canvas.drawRoundRect(tmpDst, 14f, 14f, paint)

        for (i in GameMode.entries.indices) {
            val m = GameMode.entries[i]
            val rx = left + pad + i * (tabW + gap)
            modeBtnRects[i].set(rx, tabsTop, rx + tabW, tabsTop + tabsH)
            val active = m == currentMode
            if (active) {
                val (cTop, cBot, cEdge) = when (m) {
                    GameMode.CLASSIC -> Triple(Color.rgb(110, 231, 183), Color.rgb(5, 150, 105), Color.rgb(6, 78, 59))
                    GameMode.BREEZY -> Triple(Color.rgb(125, 211, 252), Color.rgb(8, 145, 178), Color.rgb(22, 78, 99))
                    GameMode.DASH -> Triple(Color.rgb(252, 211, 77), Color.rgb(249, 115, 22), Color.rgb(154, 52, 18))
                }
                paint.color = cEdge
                tmpDst.set(rx, tabsTop + 3f, rx + tabW, tabsTop + tabsH + 3f)
                canvas.drawRoundRect(tmpDst, 11f, 11f, paint)

                paint.shader = LinearGradient(rx, tabsTop, rx, tabsTop + tabsH, cTop, cBot, Shader.TileMode.CLAMP)
                canvas.drawRoundRect(modeBtnRects[i], 11f, 11f, paint)
                paint.shader = null
            }
            textPaint.apply {
                textAlign = Paint.Align.CENTER
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                color = if (active) Color.rgb(9, 28, 18) else Color.rgb(209, 250, 229)
                textSize = 13f
            }
            canvas.drawText(m.label, modeBtnRects[i].centerX(), tabsTop + 27f, textPaint)
        }

        val hint = when (currentMode) {
            GameMode.CLASSIC -> "Wide pillars · Automatic weather & biomes"
            GameMode.BREEZY -> "Gentle fall speed · Extra-wide pillar gaps"
            GameMode.DASH -> "Fast scroll · Bobbing pillars · More dewdrops"
        }
        textPaint.apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT
            color = Color.rgb(167, 243, 208)
            textSize = 13f
        }
        canvas.drawText(hint, worldW * 0.5f, top + 168f, textPaint)

        primaryCtaRect.set(left + 22f, top + 190f, left + cardW - 22f, top + 240f)
        drawAmberButton(canvas, primaryCtaRect, "Start Game")
    }

    private fun drawPausedCard(canvas: Canvas) {
        paint.color = Color.argb(135, 0, 0, 0)
        canvas.drawRect(0f, 0f, worldW, WORLD_H, paint)

        val cardW = min(worldW - 36f, 320f)
        val cardH = 266f
        val left = (worldW - cardW) * 0.5f
        val top = 246f
        drawPanelFrame(canvas, left, top, cardW, cardH)

        drawOutlinedTitle(canvas, "Game Paused", worldW * 0.5f, top + 46f, 26f)
        textPaint.apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            color = Color.rgb(209, 250, 229)
            textSize = 14f
        }
        canvas.drawText("Score $score · ${currentMode.label}", worldW * 0.5f, top + 74f, textPaint)

        primaryCtaRect.set(left + 24f, top + 96f, left + cardW - 24f, top + 144f)
        drawAmberButton(canvas, primaryCtaRect, "Resume")

        secondaryBtnRect.set(left + 24f, top + 156f, left + cardW - 24f, top + 200f)
        drawEmeraldButton(canvas, secondaryBtnRect, "Restart Run")

        tertiaryBtnRect.set(left + 24f, top + 210f, left + cardW - 24f, top + 250f)
        textPaint.apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            color = Color.rgb(167, 243, 208)
            textSize = 15f
        }
        canvas.drawText("Title Menu", tertiaryBtnRect.centerX(), tertiaryBtnRect.centerY() + 5f, textPaint)
    }

    private fun drawGameOverCard(canvas: Canvas) {
        paint.color = Color.argb(145, 0, 0, 0)
        canvas.drawRect(0f, 0f, worldW, WORLD_H, paint)

        val cardW = min(worldW - 28f, 352f)
        val cardH = 290f
        val left = (worldW - cardW) * 0.5f
        val top = 236f
        drawPanelFrame(canvas, left, top, cardW, cardH)

        drawOutlinedTitle(canvas, "Run Complete!", worldW * 0.5f, top + 46f, 28f)

        val medal = medalForScore(score)
        textPaint.apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            color = medal.color
            textSize = 15f
        }
        canvas.drawText(medal.label, worldW * 0.5f, top + 74f, textPaint)

        // Inner score scoreboard box
        val boxLeft = left + 20f
        val boxTop = top + 90f
        val boxRight = left + cardW - 20f
        val boxBot = top + 174f
        paint.color = Color.argb(215, 9, 28, 18)
        tmpDst.set(boxLeft, boxTop, boxRight, boxBot)
        canvas.drawRoundRect(tmpDst, 16f, 16f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f
        paint.color = Color.argb(100, 52, 211, 153)
        canvas.drawRoundRect(tmpDst, 16f, 16f, paint)
        paint.style = Paint.Style.FILL

        val best = bestScores[currentMode] ?: score
        textPaint.apply {
            textAlign = Paint.Align.LEFT
            textSize = 12f
            color = Color.rgb(167, 243, 208)
        }
        canvas.drawText("SCORE", boxLeft + 16f, boxTop + 24f, textPaint)
        drawOutlinedTitle(canvas, score.toString(), boxLeft + 34f, boxTop + 62f, 34f)

        textPaint.apply {
            textAlign = Paint.Align.RIGHT
            textSize = 12f
            color = Color.rgb(252, 211, 77)
        }
        canvas.drawText(if (isNewBestRun) "NEW BEST!" else "BEST SCORE", boxRight - 16f, boxTop + 24f, textPaint)
        drawOutlinedTitle(canvas, best.toString(), boxRight - 36f, boxTop + 62f, 34f)

        textPaint.apply {
            textAlign = Paint.Align.CENTER
            textSize = 13f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            color = Color.rgb(209, 250, 229)
        }
        canvas.drawText(
            "Pillars: $pipesCleared · Swoops: $cleanSwoops · Dewdrops: $dewdropsCollected",
            worldW * 0.5f,
            top + 198f,
            textPaint
        )

        val btnY = top + 216f
        val btnH = 48f
        val splitX = left + cardW * 0.62f
        primaryCtaRect.set(left + 20f, btnY, splitX - 6f, btnY + btnH)
        secondaryBtnRect.set(splitX + 6f, btnY, left + cardW - 20f, btnY + btnH)
        drawAmberButton(canvas, primaryCtaRect, "Play Again")
        drawEmeraldButton(canvas, secondaryBtnRect, "Modes")
    }

    private fun drawPanelFrame(canvas: Canvas, left: Float, top: Float, width: Float, height: Float) {
        paint.shader = LinearGradient(
            left, top, left, top + height,
            Color.argb(244, 23, 67, 45),
            Color.argb(250, 12, 36, 24),
            Shader.TileMode.CLAMP
        )
        tmpDst.set(left, top, left + width, top + height)
        canvas.drawRoundRect(tmpDst, 26f, 26f, paint)
        paint.shader = null

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3f
        paint.color = Color.argb(205, 252, 211, 77)
        canvas.drawRoundRect(tmpDst, 26f, 26f, paint)
        paint.style = Paint.Style.FILL
    }

    private fun drawOutlinedTitle(canvas: Canvas, text: String, x: Float, y: Float, size: Float) {
        strokeTextPaint.apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            style = Paint.Style.STROKE
            strokeWidth = 5f
            textSize = size
            color = Color.rgb(31, 20, 8)
        }
        textPaint.apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            color = Color.rgb(253, 230, 138)
            textSize = size
            alpha = 255
        }
        canvas.drawText(text, x, y, strokeTextPaint)
        canvas.drawText(text, x, y, textPaint)
    }

    private fun drawAmberButton(canvas: Canvas, rect: RectF, label: String) {
        paint.color = Color.rgb(194, 65, 12)
        tmpDst.set(rect.left, rect.top + 4f, rect.right, rect.bottom + 4f)
        canvas.drawRoundRect(tmpDst, 16f, 16f, paint)

        paint.shader = LinearGradient(
            rect.left, rect.top, rect.left, rect.bottom,
            Color.rgb(252, 211, 77),
            Color.rgb(249, 115, 22),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, 16f, 16f, paint)
        paint.shader = null

        textPaint.apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            color = Color.rgb(69, 26, 3)
            textSize = 18f
        }
        canvas.drawText(label, rect.centerX(), rect.centerY() + 6f, textPaint)
    }

    private fun drawEmeraldButton(canvas: Canvas, rect: RectF, label: String) {
        paint.color = Color.rgb(6, 78, 59)
        tmpDst.set(rect.left, rect.top + 4f, rect.right, rect.bottom + 4f)
        canvas.drawRoundRect(tmpDst, 16f, 16f, paint)

        paint.color = Color.rgb(22, 101, 52)
        canvas.drawRoundRect(rect, 16f, 16f, paint)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f
        paint.color = Color.argb(140, 110, 231, 183)
        canvas.drawRoundRect(rect, 16f, 16f, paint)
        paint.style = Paint.Style.FILL

        textPaint.apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            color = Color.rgb(254, 243, 199)
            textSize = 16f
        }
        canvas.drawText(label, rect.centerX(), rect.centerY() + 6f, textPaint)
    }

    private fun drawSeamlessStrip(canvas: Canvas, bmp: Bitmap, srcY: Int, stripH: Int, scroll: Float, alpha: Int) {
        if (alpha <= 0) return
        val totalSpan = BG_W * 2f
        val wrapped = ((scroll % totalSpan) + totalSpan) % totalSpan
        var tileIdx = floor(wrapped / BG_W).toInt()
        var drawX = -(wrapped % BG_W)

        paint.alpha = alpha
        tmpSrc.set(0, srcY, bmp.width, srcY + stripH)
        while (drawX < worldW) {
            val mirrored = (tileIdx % 2) != 0
            if (mirrored) {
                canvas.save()
                canvas.translate(drawX + BG_W, 0f)
                canvas.scale(-1f, 1f)
                tmpDst.set(0f, srcY.toFloat(), BG_W, (srcY + stripH).toFloat())
                canvas.drawBitmap(bmp, tmpSrc, tmpDst, paint)
                canvas.restore()
            } else {
                tmpDst.set(drawX, srcY.toFloat(), drawX + BG_W, (srcY + stripH).toFloat())
                canvas.drawBitmap(bmp, tmpSrc, tmpDst, paint)
            }
            drawX += BG_W
            tileIdx++
        }
        paint.alpha = 255
    }
}
