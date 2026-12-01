package mk.skopje.bus.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import mk.skopje.bus.R
import mk.skopje.bus.data.Repo
import mk.skopje.bus.ui.MainActivity
import mk.skopje.bus.ui.TimetableActivity
import mk.skopje.bus.ui.hhmm
import mk.skopje.bus.ui.nowSec
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * Виџет за почетен екран: часовник + следни поаѓања на омилената постојка.
 * Часовникот (TextClock) и одбројувањето (Chronometer) се ажурираат сами; листата се освежува по секое поаѓање.
 */
class BusWidget : AppWidgetProvider() {

    companion object {
        private const val ACTION_TICK = "mk.skopje.bus.WIDGET_TICK"

        fun refreshAll(ctx: Context) {
            val app = ctx.applicationContext
            val mgr = AppWidgetManager.getInstance(app)
            val ids = mgr.getAppWidgetIds(ComponentName(app, BusWidget::class.java))
            if (ids.isEmpty()) return
            Repo.io.execute { update(app, mgr, ids) }
        }

        private fun update(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
            Repo.loadCachedBlocking(ctx)
            val views = build(ctx)
            for (id in ids) mgr.updateAppWidget(id, views)
            scheduleTick(ctx)
        }

        /** Секунди од полноќ на следното поаѓање (за закажување освежување). */
        @Volatile private var nextDep: Int? = null

        private fun build(ctx: Context): RemoteViews {
            nextDep = null
            val rv = RemoteViews(ctx.packageName, R.layout.widget_bus)
            val s = Repo.schedule
            val fav = Repo.favoriteResolved(ctx)
            var open = Intent(ctx, MainActivity::class.java)
            if (s == null) {
                rv.setViewVisibility(R.id.w_line, View.GONE)
                rv.setTextViewText(R.id.w_title, "Отвори ја апликацијата")
                rv.setTextViewText(R.id.w_times, "за да се симне возниот ред")
                rv.setTextViewText(R.id.w_next, "")
                rv.setViewVisibility(R.id.w_chrono, View.GONE)
            } else if (fav == null) {
                rv.setViewVisibility(R.id.w_line, View.GONE)
                rv.setTextViewText(R.id.w_title, "Избери линија и постојка")
                rv.setTextViewText(R.id.w_times, "Апликација → линија → постојка → 📌")
                rv.setTextViewText(R.id.w_next, "")
                rv.setViewVisibility(R.id.w_chrono, View.GONE)
            } else {
                val (r, key, stop) = fav
                val v = s.variant(r, key)!!
                val day = Repo.today(ctx, auto = true)!!
                val now = nowSec()
                val deps = s.departures(v, stop, day).filter { it.time >= now - 30 }.take(4)
                rv.setViewVisibility(R.id.w_line, View.VISIBLE)
                rv.setTextViewText(R.id.w_line, s.g.routeShort[r])
                val col = runCatching { Color.parseColor("#" + s.g.routeColor[r]) }.getOrNull()
                    ?.takeIf { Color.red(it) + Color.green(it) + Color.blue(it) <= 600 }
                rv.setInt(R.id.w_line, "setBackgroundColor", col ?: 0xFFC62828.toInt())
                rv.setTextViewText(R.id.w_title, s.g.stopNames[stop] + " → " + v.headsign)
                rv.setTextViewText(R.id.w_day, day.dayType.label)
                if (deps.isEmpty()) {
                    rv.setTextViewText(R.id.w_times, "Нема повеќе поаѓања")
                    rv.setTextViewText(R.id.w_next, "")
                    rv.setViewVisibility(R.id.w_chrono, View.GONE)
                } else {
                    rv.setTextViewText(R.id.w_times, deps.joinToString("   ") { hhmm(it.time) })
                    rv.setTextViewText(R.id.w_next, "Следен:")
                    // жив одброј до следниот автобус (без потреба од освежување секоја минута)
                    val msLeft = deps[0].time * 1000L - LocalTime.now().toNanoOfDay() / 1_000_000L
                    rv.setViewVisibility(R.id.w_chrono, View.VISIBLE)
                    rv.setChronometer(R.id.w_chrono, SystemClock.elapsedRealtime() + msLeft, "за %s", true)
                    rv.setChronometerCountDown(R.id.w_chrono, true)
                    nextDep = deps[0].time
                }
                open = Intent(ctx, TimetableActivity::class.java)
                    .putExtra("route", r).putExtra("var", key).putExtra("stop", stop)
            }
            open.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            val pi = PendingIntent.getActivity(ctx, 1, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            rv.setOnClickPendingIntent(R.id.w_root, pi)
            return rv
        }

        private fun tickIntent(ctx: Context) = PendingIntent.getBroadcast(
            ctx, 2, Intent(ctx, BusWidget::class.java).setAction(ACTION_TICK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        /**
         * Следно освежување: 30 с по заминувањето на следниот автобус, најдоцна на полноќ
         * (без будење на телефонот). Ако е дозволено, со точен аларм.
         */
        private fun scheduleTick(ctx: Context) {
            val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val zone = ZoneId.systemDefault()
            val midnight = LocalDate.now().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() + 60_000
            val startOfDay = LocalDate.now().atStartOfDay(zone).toInstant().toEpochMilli()
            val dep = nextDep
            val at = if (dep != null) minOf(startOfDay + dep * 1000L + 45_000, midnight) else midnight
            val pi = tickIntent(ctx)
            if (canExact(ctx)) am.setExact(AlarmManager.RTC, at, pi)
            else am.setWindow(AlarmManager.RTC, at, 60_000, pi)
        }

        fun canExact(ctx: Context): Boolean {
            val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            return Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
        }

        fun hasWidgets(ctx: Context) = AppWidgetManager.getInstance(ctx)
            .getAppWidgetIds(ComponentName(ctx, BusWidget::class.java)).isNotEmpty()
    }

    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        Repo.io.execute {
            try { update(ctx.applicationContext, mgr, ids) } finally { pending.finish() }
        }
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == ACTION_TICK) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, BusWidget::class.java))
            if (ids.isEmpty()) return
            onUpdate(ctx, mgr, ids)
            return
        }
        super.onReceive(ctx, intent)
    }

    override fun onDisabled(ctx: Context) {
        (ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(tickIntent(ctx))
    }
}
