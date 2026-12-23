package inc.`fun`.joyride.art

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.OvershootInterpolator
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Pixel / Material 3 dark expressive tokens and native ripple drawables.
 * Built strictly with framework views and vector drawables (no extra library deps).
 */
internal object M3 {
    const val SURFACE = 0xff0c0e13.toInt()
    const val SURFACE_CONTAINER = 0xff13161d.toInt()
    const val SURFACE_CONTAINER_HIGH = 0xff1a1e27.toInt()
    const val SURFACE_CONTAINER_HIGHEST = 0xff242934.toInt()
    const val OUTLINE = 0xff2c313d.toInt()
    const val OUTLINE_HAIRLINE = 0x22ffffff
    const val OUTLINE_SOFT = 0x2bffffff
    const val ON_SURFACE = 0xffedf1f8.toInt()
    const val ON_SURFACE_VARIANT = 0xff98a2b3.toInt()
    const val PRIMARY = 0xffa8c7fa.toInt()
    const val ON_PRIMARY = 0xff062e6f.toInt()
    const val PRIMARY_CONTAINER = 0xff141f31.toInt()
    const val PRIMARY_STROKE = 0xff2e4d78.toInt()
    const val ON_PRIMARY_CONTAINER = 0xffd3e3fd.toInt()
    const val SUCCESS = 0xff62d88e.toInt()
    const val SUCCESS_CONTAINER = 0xff13261b.toInt()
    const val SUCCESS_STROKE = 0xff28563a.toInt()
    const val SUCCESS_TEXT = 0xffdbf5e4.toInt()
    const val WARNING = 0xfff6c65b.toInt()
    const val WARNING_CONTAINER = 0xff2b2212.toInt()
    const val WARNING_STROKE = 0xff6c5323.toInt()
    const val RIPPLE = 0x2ea8c7fa
    const val RIPPLE_DARK = 0x22000000

    fun shape(context: Context, fill: Int, radiusDp: Int, stroke: Int = 0, strokeWidthDp: Int = 1) =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = context.dp(radiusDp).toFloat()
            if (stroke != 0) setStroke(maxOf(1, context.dp(strokeWidthDp)), stroke)
        }

    fun ripple(context: Context, fill: Int, radiusDp: Int, stroke: Int = 0, rippleColor: Int = RIPPLE) =
        RippleDrawable(
            ColorStateList.valueOf(rippleColor),
            shape(context, fill, radiusDp, stroke),
            shape(context, Color.WHITE, radiusDp),
        )

    fun ovalRipple(context: Context, rippleColor: Int = RIPPLE) =
        RippleDrawable(
            ColorStateList.valueOf(rippleColor),
            null,
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
            },
        )

    private val buttonRole = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = Button::class.java.name
        }
    }

    fun attachPressFeedback(view: View) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN ->
                    v.animate().scaleX(0.96f).scaleY(0.96f).setDuration(80).setInterpolator(null).start()
                android.view.MotionEvent.ACTION_UP,
                android.view.MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setDuration(180).setInterpolator(OvershootInterpolator(1.2f)).start()
            }
            false
        }
    }

    fun chevronDrawable(context: Context, color: Int): Drawable {
        val size = context.dp(12)
        return object : Drawable() {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                style = Paint.Style.STROKE
                strokeWidth = context.dp(2).toFloat() * 0.72f
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            private val path = Path()
            override fun getIntrinsicWidth() = size
            override fun getIntrinsicHeight() = size
            override fun draw(canvas: Canvas) {
                val w = bounds.width().toFloat()
                val h = bounds.height().toFloat()
                path.reset()
                path.moveTo(bounds.left + w * 0.22f, bounds.top + h * 0.37f)
                path.lineTo(bounds.left + w * 0.50f, bounds.top + h * 0.67f)
                path.lineTo(bounds.left + w * 0.78f, bounds.top + h * 0.37f)
                canvas.drawPath(path, paint)
            }
            override fun setAlpha(alpha: Int) { paint.alpha = alpha }
            override fun setColorFilter(cf: ColorFilter?) { paint.colorFilter = cf }
            @Deprecated("Deprecated in Java")
            override fun getOpacity() = PixelFormat.TRANSLUCENT
        }
    }

    fun checkDrawable(context: Context, color: Int, sizeDp: Int = 13): Drawable {
        val size = context.dp(sizeDp)
        return object : Drawable() {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                style = Paint.Style.STROKE
                strokeWidth = context.dp(2).toFloat() * 0.85f
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            private val path = Path()
            override fun getIntrinsicWidth() = size
            override fun getIntrinsicHeight() = size
            override fun draw(canvas: Canvas) {
                val w = bounds.width().toFloat()
                val h = bounds.height().toFloat()
                path.reset()
                path.moveTo(bounds.left + w * 0.18f, bounds.top + h * 0.54f)
                path.lineTo(bounds.left + w * 0.42f, bounds.top + h * 0.76f)
                path.lineTo(bounds.left + w * 0.82f, bounds.top + h * 0.26f)
                canvas.drawPath(path, paint)
            }
            override fun setAlpha(alpha: Int) { paint.alpha = alpha }
            override fun setColorFilter(cf: ColorFilter?) { paint.colorFilter = cf }
            @Deprecated("Deprecated in Java")
            override fun getOpacity() = PixelFormat.TRANSLUCENT
        }
    }

    /** Equal-width two-line mode selector pill matching the reference header cards. */
    fun modeCard(
        context: Context,
        iconRes: Int,
        iconTint: Int?,
        title: String,
        subtitle: String,
        containerColor: Int,
        strokeColor: Int,
        onClick: () -> Unit,
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = context.dp(56)
        setPadding(context.dp(14), context.dp(10), context.dp(14), context.dp(10))
        background = ripple(context, containerColor, 100, stroke = strokeColor)
        isClickable = true
        isFocusable = true
        filterTouchesWhenObscured = true
        accessibilityDelegate = buttonRole
        contentDescription = "$title, $subtitle"

        addView(ImageView(context).apply {
            setImageResource(iconRes)
            if (iconTint != null) imageTintList = ColorStateList.valueOf(iconTint)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }, LinearLayout.LayoutParams(context.dp(22), context.dp(22)).apply { marginEnd = context.dp(10) })

        val copy = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val titleRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(context).apply {
                    text = title
                    textSize = 13.5f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    includeFontPadding = false
                    setTextColor(ON_SURFACE)
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                addView(View(context).apply {
                    background = chevronDrawable(context, 0xb8edf1f8.toInt())
                }, LinearLayout.LayoutParams(context.dp(11), context.dp(11)).apply { marginStart = context.dp(5) })
            }
            addView(titleRow, WRAP_CONTENT, WRAP_CONTENT)
            addView(TextView(context).apply {
                text = subtitle
                textSize = 11f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                includeFontPadding = false
                setTextColor(ON_SURFACE_VARIANT)
                setPadding(0, context.dp(2), 0, 0)
            }, WRAP_CONTENT, WRAP_CONTENT)
        }
        addView(copy, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        attachPressFeedback(this)
        setOnClickListener { onClick() }
    }

    /** Rounded 2-line tile inside the Quick Actions card. */
    fun quickActionButton(context: Context, item: QuickActionItem): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = context.dp(58)
        setPadding(context.dp(12), context.dp(10), context.dp(12), context.dp(10))
        background = ripple(context, SURFACE_CONTAINER_HIGH, 16, stroke = OUTLINE)
        isClickable = true
        isFocusable = true
        filterTouchesWhenObscured = true
        accessibilityDelegate = buttonRole
        contentDescription = "${item.title}. ${item.subtitle}"

        addView(ImageView(context).apply {
            setImageResource(item.iconRes)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }, LinearLayout.LayoutParams(context.dp(20), context.dp(20)).apply { marginEnd = context.dp(10) })

        val copy = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                text = item.title
                textSize = 13f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                includeFontPadding = false
                setTextColor(ON_SURFACE)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }, WRAP_CONTENT, WRAP_CONTENT)
            addView(TextView(context).apply {
                text = item.subtitle
                textSize = 10.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                includeFontPadding = false
                setTextColor(ON_SURFACE_VARIANT)
                setPadding(0, context.dp(2), 0, 0)
            }, WRAP_CONTENT, WRAP_CONTENT)
        }
        addView(copy, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        attachPressFeedback(this)
        setOnClickListener { item.onClick() }
    }

    /** Tonal pill button styled like Material 3 filled/tonal/outlined buttons. */
    fun dialogButton(
        context: Context,
        label: String,
        fill: Int = SURFACE_CONTAINER_HIGHEST,
        textColor: Int = ON_SURFACE,
        stroke: Int = OUTLINE_HAIRLINE,
        onClick: () -> Unit = {},
    ): TextView = TextView(context).apply {
        text = label
        textSize = 13.5f
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
        minimumHeight = context.dp(42)
        setPadding(context.dp(14), context.dp(10), context.dp(14), context.dp(10))
        setTextColor(textColor)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        background = ripple(context, fill, 100, stroke = stroke, rippleColor = if (fill == PRIMARY) RIPPLE_DARK else RIPPLE)
        isClickable = true
        isFocusable = true
        filterTouchesWhenObscured = true
        accessibilityDelegate = buttonRole
        attachPressFeedback(this)
        setOnClickListener { onClick() }
    }

    /** Symmetrical tonal permission tile with checkmark/dot and trailing status pill. */
    fun permissionButton(context: Context, item: PermissionItem): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = context.dp(46)
        setPadding(context.dp(12), context.dp(8), context.dp(10), context.dp(8))
        val fill = if (item.granted) SUCCESS_CONTAINER else WARNING_CONTAINER
        val stroke = if (item.granted) SUCCESS_STROKE else WARNING_STROKE
        val labelColor = if (item.granted) SUCCESS_TEXT else ON_SURFACE
        val badgeFill = if (item.granted) 0x2662d88e else 0x2cf6c65b
        val badgeText = if (item.granted) SUCCESS else WARNING
        background = ripple(context, fill, 14, stroke = stroke)
        isClickable = true
        isFocusable = true
        filterTouchesWhenObscured = true
        accessibilityDelegate = buttonRole
        contentDescription = "${item.label}: ${item.badge}. ${item.description}"

        if (item.granted) {
            addView(View(context).apply {
                background = checkDrawable(context, SUCCESS)
            }, LinearLayout.LayoutParams(context.dp(13), context.dp(13)).apply { marginEnd = context.dp(8) })
        } else {
            addView(View(context).apply {
                background = shape(context, WARNING, 100)
            }, LinearLayout.LayoutParams(context.dp(8), context.dp(8)).apply {
                marginStart = context.dp(2)
                marginEnd = context.dp(9)
            })
        }

        addView(TextView(context).apply {
            text = item.label
            textSize = 12.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            setTextColor(labelColor)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = context.dp(6) })

        addView(TextView(context).apply {
            text = item.badge
            textSize = 11f
            maxLines = 1
            includeFontPadding = false
            setTextColor(badgeText)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(context.dp(9), context.dp(3), context.dp(9), context.dp(3))
            background = shape(context, badgeFill, 100)
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))

        attachPressFeedback(this)
        setOnClickListener { item.onClick() }
    }
}

internal data class QuickActionItem(
    val iconRes: Int,
    val title: String,
    val subtitle: String,
    val onClick: () -> Unit,
)

internal data class PermissionItem(
    val id: String,
    val label: String,
    val badge: String,
    val description: String,
    val granted: Boolean,
    val onClick: () -> Unit,
)

internal data class HomeStatusModel(
    val headerTitle: String,
    val headerIconRes: Int,
    val headerIconTint: Int?,
    val providerLabel: String,
    val providerSub: String,
    val providerIconRes: Int,
    val providerIconTint: Int?,
    val controlLabel: String,
    val controlSub: String,
    val controlIconRes: Int,
    val controlIconTint: Int?,
    val controlReady: Boolean,
    val quickActions: List<QuickActionItem>,
    val quickActionsSummary: String,
    val permissions: List<PermissionItem>,
    val permissionsSummary: String,
    val allReady: Boolean,
    val onProviderTap: () -> Unit,
    val onControlTap: () -> Unit,
    val onSignOutTap: () -> Unit,
)
