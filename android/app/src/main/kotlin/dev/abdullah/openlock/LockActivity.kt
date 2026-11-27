package dev.abdullah.openlock

import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.FragmentActivity
import java.security.SecureRandom

class LockActivity : FragmentActivity() {

    private lateinit var store: ConfigStore
    private var lockedPackage: String = ""
    private var pin = StringBuilder()
    private var failedAttempts = 0
    private var locked = false

    private var realLockShown = false
    private var biometricInFlight = false

    private lateinit var regular: Typeface
    private lateinit var medium: Typeface
    private lateinit var semiBold: Typeface
    private lateinit var dotsRow: LinearLayout
    private lateinit var subtitleView: TextView
    private lateinit var backspaceKey: View
    private lateinit var okKey: TextView
    private lateinit var keypad: LinearLayout

    private val keys = mutableListOf<View>()
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
            )
        }

        store = ConfigStore.get(this)
        lockedPackage = intent.getStringExtra(EXTRA_PACKAGE).orEmpty()

        applyTransparentSystemBars()

        if (store.fakeCoverEnabled()) {
            setContentView(buildDecoyView())
        } else {
            showRealLock()
        }
    }

    override fun onResume() {
        super.onResume()
        if (realLockShown) triggerBiometric()
    }

    private fun showRealLock() {
        regular = ResourcesCompat.getFont(this, R.font.mona_sans_regular) ?: Typeface.DEFAULT
        medium = ResourcesCompat.getFont(this, R.font.mona_sans_medium) ?: Typeface.DEFAULT
        semiBold = ResourcesCompat.getFont(this, R.font.mona_sans_semibold) ?: Typeface.DEFAULT
        setContentView(buildSamsungOneUiLockView())
        realLockShown = true
        triggerBiometric()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        lockedPackage = intent.getStringExtra(EXTRA_PACKAGE) ?: lockedPackage
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        goHome()
    }

    // --- Samsung One UI Lock Screen Construction ----------------------------

    private fun buildSamsungOneUiLockView(): View {
        val rootFrame = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }

        // Pre-rendered smooth atmospheric backdrop (zero GPU RenderEffect lag on Exynos 850)
        val backdropView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageDrawable(BitmapDrawable(resources, createBlurredBackdropBitmap()))
        }
        rootFrame.addView(
            backdropView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )

        // Subtle dark scrim matching One UI lock screen contrast
        rootFrame.addView(
            View(this).apply { setBackgroundColor(Color.parseColor("#33000000")) },
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        root.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) {
                val width = right - left - root.paddingLeft - root.paddingRight
                val height = bottom - top - root.paddingTop - root.paddingBottom
                root.post { sizeKeypad(width, height) }
            }
        }

        // Top white padlock icon
        val lockIconView = ImageView(this).apply {
            setImageBitmap(createPadlockBitmap(dp(26)))
            contentDescription = "Locked"
        }
        root.addView(
            lockIconView,
            LinearLayout.LayoutParams(dp(26), dp(26)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(28)
            },
        )

        root.addView(View(this), LinearLayout.LayoutParams(0, 0, 1f))

        // "Enter PIN"
        val titleView = text("Enter PIN", 20f, medium, Color.WHITE).apply {
            letterSpacing = 0.01f
        }
        root.addView(
            titleView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        // Exact subtitle from screenshot: "Your PIN contains at least 4 digits."
        subtitleView = text("Your PIN contains at least 4 digits.", 14f, regular, Color.parseColor("#F0FFFFFF")).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        root.addView(
            subtitleView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(6)
                marginStart = dp(24)
                marginEnd = dp(24)
            },
        )

        // White PIN dots row
        dotsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        root.addView(
            dotsRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(32)).apply {
                topMargin = dp(6)
                bottomMargin = dp(4)
            },
        )

        // 3x4 Frosted Circle Keypad
        keypad = buildSamsungKeypad()
        root.addView(
            keypad,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            },
        )

        // Exact bottom frosted pill button matching screenshot ("Emergency call" style; exits cleanly to Home)
        val pillButton = TextView(this).apply {
            text = if (store.biometricEnabled()) "Use fingerprint" else "Cancel"
            textSize = 14f
            typeface = medium
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(10), dp(24), dp(10))
            background = pillBackground()
            setOnClickListener {
                if (store.biometricEnabled()) triggerBiometric() else goHome()
            }
        }
        root.addView(
            pillButton,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(24)
            },
        )

        // Bottom-right Samsung '<' Back Chevron
        val bottomNavRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), dp(52), dp(12))
        }
        val backChevron = ImageView(this).apply {
            setImageBitmap(createBackChevronBitmap(dp(26)))
            contentDescription = "Back"
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setOnClickListener { goHome() }
        }
        bottomNavRow.addView(backChevron, LinearLayout.LayoutParams(dp(42), dp(42)))
        root.addView(
            bottomNavRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        rootFrame.addView(
            root,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )

        updateDots()
        return rootFrame
    }

    private fun buildSamsungKeypad(): LinearLayout {
        val digits = (1..10).map { (it % 10).toString() }.toMutableList()
        if (store.randomizeKeypad()) digits.shuffle(SecureRandom())

        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }

        keys.clear()

        fun addKeyRow(rowViews: List<View>, isLastRow: Boolean) {
            val line = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            rowViews.forEachIndexed { index, keyView ->
                line.addView(
                    keyView,
                    LinearLayout.LayoutParams(dp(KEY_DEFAULT_DP), dp(KEY_DEFAULT_DP)).apply {
                        if (index > 0) marginStart = dp(COL_GAP_DP)
                    },
                )
            }
            grid.addView(
                line,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    if (!isLastRow) bottomMargin = dp(ROW_GAP_DP)
                },
            )
        }

        for (r in 0 until 3) {
            val rowKeys = (0 until 3).map { c -> samsungCircleDigitKey(digits[r * 3 + c]) }
            addKeyRow(rowKeys, isLastRow = false)
        }

        backspaceKey = samsungBackspaceKey()
        val zeroKey = samsungCircleDigitKey(digits[9])
        okKey = samsungOkKey()

        addKeyRow(listOf(backspaceKey, zeroKey, okKey), isLastRow = true)
        keys += backspaceKey
        keys += okKey

        return grid
    }

    private fun samsungCircleDigitKey(digit: String): View {
        val subLetters = T9_MAP[digit].orEmpty()
        val isZero = digit == "0"

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = frostedCircleBackground()
            isClickable = true
            isFocusable = true
            setOnClickListener { onDigit(digit) }
        }

        val digitView = TextView(this).apply {
            text = digit
            textSize = 31f
            typeface = regular
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            includeFontPadding = false
        }
        container.addView(digitView)

        // Keys 1..9 share the exact same top baseline (1 gets an invisible spacer line so it aligns with 2 & 3);
        // Key 0 is centered vertically inside its circle just like One UI.
        if (!isZero) {
            val lettersView = TextView(this).apply {
                text = if (subLetters.isNotEmpty()) subLetters else " "
                textSize = 10f
                typeface = regular
                letterSpacing = 0.10f
                setTextColor(if (subLetters.isNotEmpty()) Color.parseColor("#D6FFFFFF") else Color.TRANSPARENT)
                gravity = Gravity.CENTER
                includeFontPadding = false
            }
            container.addView(
                lettersView,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = dp(1)
                },
            )
        }

        keys += container
        return container
    }

    private fun samsungBackspaceKey(): View = ImageView(this).apply {
        setImageBitmap(createBackspaceBitmap(dp(24)))
        scaleType = ImageView.ScaleType.CENTER
        contentDescription = "Delete digit"
        background = borderlessCircleRipple()
        setOnClickListener { onBackspace() }
    }

    private fun samsungOkKey(): TextView = TextView(this).apply {
        text = "OK"
        textSize = 20f
        typeface = medium
        letterSpacing = 0.03f
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        background = borderlessCircleRipple()
        setOnClickListener { onSubmit() }
    }

    private fun frostedCircleBackground(): Drawable {
        val fill = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#33FFFFFF"))
        }
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
        }
        return RippleDrawable(
            ColorStateList.valueOf(Color.parseColor("#4DFFFFFF")),
            fill,
            mask,
        )
    }

    private fun borderlessCircleRipple(): Drawable {
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
        }
        return RippleDrawable(
            ColorStateList.valueOf(Color.parseColor("#33FFFFFF")),
            null,
            mask,
        )
    }

    private fun pillBackground(): Drawable {
        val fill = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(100).toFloat()
            setColor(Color.parseColor("#38FFFFFF"))
        }
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(100).toFloat()
            setColor(Color.WHITE)
        }
        return RippleDrawable(
            ColorStateList.valueOf(Color.parseColor("#4DFFFFFF")),
            fill,
            mask,
        )
    }

    private fun sizeKeypad(availableWidthPx: Int, availableHeightPx: Int) {
        val maxCircleByWidth = (availableWidthPx - dp(116)) / 3
        val maxCircleByHeight = (availableHeightPx - dp(260)) / 4
        val circleSize = minOf(maxCircleByWidth, maxCircleByHeight)
            .coerceIn(dp(56), dp(KEY_DEFAULT_DP))

        for (k in keys) {
            k.layoutParams = k.layoutParams.apply {
                width = circleSize
                height = circleSize
            }
        }
    }

    // --- Pre-rendered Smooth Graphics (Zero Runtime GPU Lag) ----------------

    private fun createBlurredBackdropBitmap(): Bitmap {
        val w = 180
        val h = 400
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)

        paint.shader = LinearGradient(
            0f, 0f, w * 0.25f, h.toFloat(),
            intArrayOf(
                Color.parseColor("#4A5048"),
                Color.parseColor("#112E36"),
                Color.parseColor("#5A2E22"),
                Color.parseColor("#2A1A15"),
            ),
            floatArrayOf(0f, 0.34f, 0.68f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)

        paint.shader = RadialGradient(
            w * 0.18f, h * 0.14f, w * 0.65f,
            intArrayOf(Color.parseColor("#669E988A"), Color.TRANSPARENT),
            null,
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)

        paint.shader = RadialGradient(
            w * 0.50f, h * 0.56f, w * 0.72f,
            intArrayOf(Color.parseColor("#558B9494"), Color.TRANSPARENT),
            null,
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)

        return bmp
    }

    private fun createPadlockBitmap(sizePx: Int): Bitmap {
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val s = sizePx.toFloat()

        val shacklePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = s * 0.105f
            strokeCap = Paint.Cap.ROUND
        }
        val shackleRect = android.graphics.RectF(s * 0.30f, s * 0.12f, s * 0.70f, s * 0.52f)
        canvas.drawArc(shackleRect, 180f, 180f, false, shacklePaint)
        canvas.drawLine(s * 0.30f, s * 0.32f, s * 0.30f, s * 0.44f, shacklePaint)
        canvas.drawLine(s * 0.70f, s * 0.32f, s * 0.70f, s * 0.44f, shacklePaint)

        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        val bodyRect = android.graphics.RectF(s * 0.20f, s * 0.42f, s * 0.80f, s * 0.88f)
        canvas.drawRoundRect(bodyRect, s * 0.12f, s * 0.12f, bodyPaint)

        val holePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#2B3332")
            style = Paint.Style.FILL
        }
        canvas.drawCircle(s * 0.50f, s * 0.61f, s * 0.055f, holePaint)
        canvas.drawRoundRect(
            android.graphics.RectF(s * 0.47f, s * 0.61f, s * 0.53f, s * 0.74f),
            s * 0.02f,
            s * 0.02f,
            holePaint,
        )

        return bmp
    }

    private fun createBackChevronBitmap(sizePx: Int): Bitmap {
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val s = sizePx.toFloat()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E6FFFFFF")
            style = Paint.Style.STROKE
            strokeWidth = s * 0.09f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val path = android.graphics.Path().apply {
            moveTo(s * 0.62f, s * 0.24f)
            lineTo(s * 0.36f, s * 0.50f)
            lineTo(s * 0.62f, s * 0.76f)
        }
        canvas.drawPath(path, paint)
        return bmp
    }

    private fun createBackspaceBitmap(sizePx: Int): Bitmap {
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val s = sizePx.toFloat()
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        val tagPath = android.graphics.Path().apply {
            moveTo(s * 0.32f, s * 0.22f)
            lineTo(s * 0.88f, s * 0.22f)
            lineTo(s * 0.88f, s * 0.78f)
            lineTo(s * 0.32f, s * 0.78f)
            lineTo(s * 0.10f, s * 0.50f)
            close()
        }
        canvas.drawPath(tagPath, bodyPaint)

        val xPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#2B3332")
            style = Paint.Style.STROKE
            strokeWidth = s * 0.085f
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(s * 0.46f, s * 0.39f, s * 0.68f, s * 0.61f, xPaint)
        canvas.drawLine(s * 0.68f, s * 0.39f, s * 0.46f, s * 0.61f, xPaint)
        return bmp
    }

    private fun applyTransparentSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.TRANSPARENT
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
    }

    private fun buildDecoyView(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#B0000000"))
            setPadding(dp(32), dp(32), dp(32), dp(32))
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ContextCompat.getColor(this@LockActivity, R.color.lockSurface))
            setPadding(dp(24), dp(24), dp(24), dp(16))
        }
        card.addView(TextView(this).apply {
            text = "${appLabel(lockedPackage)} keeps stopping"
            setTextColor(ContextCompat.getColor(this@LockActivity, R.color.lockTextPrimary))
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
        })
        card.addView(TextView(this).apply {
            text = "Close app"
            setTextColor(ContextCompat.getColor(this@LockActivity, R.color.lockAccent))
            textSize = 15f
            gravity = Gravity.END
            setPadding(0, dp(24), 0, 0)
            setOnClickListener { goHome() }
        })
        card.setOnLongClickListener {
            showRealLock()
            true
        }
        root.addView(card)
        return root
    }

    // --- Input Handling & PIN Verification ----------------------------------

    private fun onDigit(digit: String) {
        if (locked || pin.length >= 12) return
        pin.append(digit)
        subtitleView.setTextColor(Color.parseColor("#F0FFFFFF"))
        subtitleView.text = "Your PIN contains at least 4 digits."
        updateDots()
    }

    private fun onBackspace() {
        if (locked || pin.isEmpty()) return
        pin.deleteCharAt(pin.length - 1)
        updateDots()
    }

    private fun onSubmit() {
        if (locked || pin.length < MIN_PIN) return
        val hash = store.pinHash()
        val salt = store.pinSalt()
        if (hash == null || salt == null) {
            unlockAndFinish()
            return
        }
        if (PinVerifier.verify(pin.toString(), salt, hash, store.pinIterations())) {
            unlockAndFinish()
        } else {
            onWrongPin()
        }
    }

    private fun onWrongPin() {
        failedAttempts++
        pin = StringBuilder()
        updateDots()
        subtitleView.setTextColor(Color.parseColor("#FFFF8A80"))
        subtitleView.text = "Incorrect PIN. Try again."

        if (store.intruderCaptureEnabled() && failedAttempts == store.intruderThreshold()) {
            IntruderCapture.record(this, store, lockedPackage, attemptPhoto = true)
        }
        if (failedAttempts >= MAX_FREE_ATTEMPTS) {
            startCooldown(cooldownSeconds(failedAttempts))
        }
    }

    private fun startCooldown(seconds: Int) {
        locked = true
        updateDots()
        var remaining = seconds
        val runnable = object : Runnable {
            override fun run() {
                if (remaining <= 0) {
                    locked = false
                    subtitleView.setTextColor(Color.parseColor("#F0FFFFFF"))
                    subtitleView.text = "Your PIN contains at least 4 digits."
                    updateDots()
                    return
                }
                subtitleView.setTextColor(Color.parseColor("#FFFF8A80"))
                subtitleView.text = "Too many attempts. Try again in ${countdown(remaining)}."
                remaining--
                handler.postDelayed(this, 1000)
            }
        }
        handler.post(runnable)
    }

    private fun unlockAndFinish() {
        LockSession.markUnlocked(lockedPackage)
        finish()
    }

    private fun updateDots() {
        dotsRow.removeAllViews()
        for (i in 0 until pin.length) {
            val dot = View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.WHITE)
                }
            }
            dotsRow.addView(
                dot,
                LinearLayout.LayoutParams(dp(DOT_DP), dp(DOT_DP)).apply {
                    marginStart = dp(7)
                    marginEnd = dp(7)
                },
            )
        }
        for (key in keys) key.alpha = if (locked) DISABLED_ALPHA else 1f
        if (!locked) {
            backspaceKey.alpha = if (pin.isEmpty()) 0.45f else 1f
            okKey.alpha = if (pin.length < MIN_PIN) 0.45f else 1f
        }
    }

    // --- Biometric ----------------------------------------------------------

    private fun triggerBiometric() {
        if (biometricInFlight) return
        if (!store.biometricEnabled()) return

        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.BIOMETRIC_WEAK
        val canAuth = BiometricManager.from(this).canAuthenticate(authenticators)
        if (canAuth != BiometricManager.BIOMETRIC_SUCCESS) {
            return
        }

        biometricInFlight = true
        val prompt = BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(
                    result: BiometricPrompt.AuthenticationResult,
                ) {
                    biometricInFlight = false
                    unlockAndFinish()
                }

                override fun onAuthenticationError(
                    errorCode: Int,
                    errString: CharSequence,
                ) {
                    biometricInFlight = false
                }

                override fun onAuthenticationFailed() {}
            },
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Unlock ${appLabel(lockedPackage)}")
            .setSubtitle("Use your fingerprint or enter your PIN")
            .setNegativeButtonText("Use PIN")
            .setAllowedAuthenticators(authenticators)
            .build()
        runCatching { prompt.authenticate(info) }.onFailure {
            biometricInFlight = false
        }
    }

    // --- Helpers ------------------------------------------------------------

    private fun text(value: String, sp: Float, face: Typeface, color: Int) = TextView(this).apply {
        text = value
        textSize = sp
        typeface = face
        gravity = Gravity.CENTER
        setTextColor(color)
        includeFontPadding = false
    }

    private fun goHome() {
        val home = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        runCatching { startActivity(home) }
        finish()
    }

    private fun appLabel(pkg: String): String {
        return try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        } catch (e: Exception) {
            "this app"
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    companion object {
        const val EXTRA_PACKAGE = "package"

        private val T9_MAP = mapOf(
            "1" to "",
            "2" to "ABC",
            "3" to "DEF",
            "4" to "GHI",
            "5" to "JKL",
            "6" to "MNO",
            "7" to "PQRS",
            "8" to "TUV",
            "9" to "WXYZ",
            "0" to "",
        )

        private const val KEY_DEFAULT_DP = 76
        private const val COL_GAP_DP = 24
        private const val ROW_GAP_DP = 14
        private const val DOT_DP = 11
        private const val DISABLED_ALPHA = 0.4f

        private fun countdown(seconds: Int): String = "%d:%02d".format(seconds / 60, seconds % 60)
        private const val MIN_PIN = 4
        private const val MAX_FREE_ATTEMPTS = 5

        private fun cooldownSeconds(attempts: Int): Int {
            if (attempts < MAX_FREE_ATTEMPTS) return 0
            var seconds = 30
            repeat(attempts - MAX_FREE_ATTEMPTS) {
                seconds *= 2
                if (seconds >= 900) return 900
            }
            return seconds
        }
    }
}
