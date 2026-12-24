package inc.`fun`.joyride

import android.app.Activity
import android.app.ActivityOptions
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.BaseAdapter
import android.widget.GridView
import android.widget.TextView
import inc.`fun`.joyride.art.dp

/** Stands in for the launcher on displays that don't have one. */
class AppsActivity : Activity() {
    companion object {
        // The one Joyride screen a session may control.
        var resumedOn: Int? = null
            private set

        fun show(context: Context, display: Int) = context.startActivity(
            Intent(context, AppsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ActivityOptions.makeBasic().setLaunchDisplayId(display).toBundle())
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val apps = packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it to it.loadLabel(packageManager).toString() }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.second })
        setContentView(GridView(this).apply {
            numColumns = GridView.AUTO_FIT
            columnWidth = dp(104)
            verticalSpacing = dp(16)
            clipToPadding = false
            setOnApplyWindowInsetsListener { v, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(safe.left + dp(16), safe.top + dp(16), safe.right + dp(16), safe.bottom + dp(16))
                insets
            }
            adapter = object : BaseAdapter() {
                override fun getCount() = apps.size
                override fun getItem(position: Int) = apps[position]
                override fun getItemId(position: Int) = position.toLong()
                override fun getView(position: Int, old: View?, parent: ViewGroup): View {
                    val (app, label) = apps[position]
                    return (old as? TextView ?: TextView(context).apply {
                        gravity = Gravity.CENTER_HORIZONTAL
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        compoundDrawablePadding = dp(8)
                        setPadding(dp(4), dp(8), dp(4), dp(8))
                    }).apply {
                        text = label
                        val icon = app.loadIcon(packageManager).apply { setBounds(0, 0, dp(48), dp(48)) }
                        setCompoundDrawables(null, icon, null, null)
                    }
                }
            }
            setOnItemClickListener { _, _, position, _ ->
                val info = apps[position].first.activityInfo
                try {
                    startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                        .setComponent(ComponentName(info.packageName, info.name))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED),
                        ActivityOptions.makeBasic().setLaunchDisplayId(context.display.displayId).toBundle())
                } catch (_: ActivityNotFoundException) {
                    // The app was removed after the list loaded.
                } catch (_: SecurityException) {
                    // Some launcher entries can't be opened by other apps.
                }
            }
        })
    }

    override fun onResume() {
        super.onResume()
        resumedOn = display?.displayId
    }

    override fun onPause() {
        resumedOn = null
        super.onPause()
    }
}
