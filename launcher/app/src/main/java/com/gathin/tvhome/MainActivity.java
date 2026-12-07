package com.gathin.tvhome;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.LauncherApps;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.UserHandle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AnimationUtils;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LayoutAnimationController;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TableLayout;
import android.widget.TableRow;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.dynamicanimation.animation.DynamicAnimation;
import androidx.dynamicanimation.animation.SpringAnimation;
import androidx.dynamicanimation.animation.SpringForce;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * tvOS style home: black, a pinned dock row, an app grid, and one glass highlight that springs between tiles.
 */
public class MainActivity extends Activity implements AppAdapter.TileListener {

    /** Tiles per row and dock slots (res/values/config.xml, columns). Set in onCreate. */
    static int COLUMNS = 4;
    private static final long MINUTE_MS = 60_000L;
    private String liveTvPkg;

    private AppAdapter adapter;
    private RecyclerView grid;
    private FrameLayout root;
    private GlassView glass;
    private View ambient;
    private TextView heroName;
    private GradientDrawable ambientGlow;
    private int ambientColor;
    private boolean heroShown;
    private TextView greeting;
    private TextView btnWifi;
    private ImageView wallpaper;
    private int currentWallpaperRes = 0;
    private boolean isDockPeeking = false;
    private ValueAnimator dockPeekAnimator;
    private float peekOffset;
    private String peekDepthPref = "ultra";
    private boolean isTopBarShowText = true;
    private View settingsOverlay;
    private TextView btnTopStyleText, btnTopStyleIcon;
    private TextView btnPeekUltra, btnPeekBalanced, btnPeekNone;
    private TextView btnWallAuto, btnWallDay, btnWallNight, btnWallCustom;
    private TextView[] btnDim;
    private View scrim;
    /** Opacidad del velo negro sobre el fondo, de Suave a Maximo. */
    private static final int[] SCRIM_ALPHA = {0x2E, 0x59, 0x80, 0xA6};
    private View quickOverlay;
    private LinearLayout quickItems;
    private View wallpaperOverlay;
    private RecyclerView wallGrid;
    private TextView wallPickInfo, wallEmpty;
    private WallpaperPickerAdapter wallAdapter;
    private long customWallpaperStamp = -1;
    private static final int REQ_READ_IMAGES = 41;
    private SpringAnimation springX, springY;
    private float glassTargetX, glassTargetY;
    private boolean glassShown;
    private int lastFocused = 0;
    private float density;

    private final Handler handler = new Handler(Looper.getMainLooper());

    // ---- apps instaladas / quitadas sin reiniciar la TV -------------------------------------------
    // Antes la lista solo se leia al arrancar (cuadricula vacia), asi que una app nueva no salia hasta
    // reiniciar la TV. Android avisa a los launchers por LauncherApps.Callback: si el inicio esta en
    // pantalla se recarga al momento; si no, se marca y se recarga al volver (onResume).
    private LauncherApps launcherApps;
    private boolean appsDirty;
    private boolean resumed;
    private final Runnable reloadApps = this::reloadAppsNow;
    private final LauncherApps.Callback appsCallback = new LauncherApps.Callback() {
        @Override public void onPackageRemoved(String pkg, UserHandle user) { onAppsChanged("quitada " + pkg); }
        @Override public void onPackageAdded(String pkg, UserHandle user) { onAppsChanged("instalada " + pkg); }
        @Override public void onPackageChanged(String pkg, UserHandle user) { onAppsChanged("cambiada " + pkg); }
        @Override public void onPackagesAvailable(String[] pkgs, UserHandle user, boolean replacing) { onAppsChanged("disponibles " + java.util.Arrays.toString(pkgs)); }
        @Override public void onPackagesUnavailable(String[] pkgs, UserHandle user, boolean replacing) { onAppsChanged("no disponibles " + java.util.Arrays.toString(pkgs)); }
    };

    private void onAppsChanged(String why) {
        android.util.Log.i("TvHome", "aviso de apps: " + why + (resumed ? " (recarga ya)" : " (recarga al volver al inicio)"));
        appsDirty = true;
        if (!resumed) return;
        // Una instalacion manda varios avisos seguidos (added + changed): se juntan en una sola recarga.
        handler.removeCallbacks(reloadApps);
        handler.postDelayed(reloadApps, 400);
    }

    private void reloadAppsNow() {
        handler.removeCallbacks(reloadApps);
        if (adapter.isMoving()) return;   // se recarga al soltar el mosaico (finishMove)
        appsDirty = false;
        boolean hadFocus = grid.hasFocus();
        adapter.reload();
        android.util.Log.i("TvHome", "apps recargadas: " + adapter.getItemCount() + " mosaicos");
        if (hadFocus) grid.post(() -> focusTile(lastFocused));
    }
    private final Runnable minuteTick = new Runnable() {
        @Override
        public void run() {
            updateGreeting();
            updateWifiLabel();
            updateWallpaper();
            handler.postDelayed(this, MINUTE_MS);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        density = getResources().getDisplayMetrics().density;
        COLUMNS = Math.max(1, getResources().getInteger(R.integer.columns));
        liveTvPkg = getString(R.string.live_tv_package).trim();

        SharedPreferences prefs = getSharedPreferences("tvhome_prefs", MODE_PRIVATE);
        peekDepthPref = prefs.getString("dock_peek_depth", "ultra");
        updatePeekOffset();

        root = findViewById(R.id.root);
        glass = findViewById(R.id.glass);
        ambient = findViewById(R.id.ambient);
        heroName = findViewById(R.id.heroName);
        ambientGlow = new GradientDrawable();
        ambientGlow.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        ambientGlow.setGradientCenter(0.32f, 0.42f);
        ambient.setBackground(ambientGlow);
        ambient.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) ->
                ambientGlow.setGradientRadius((r - l) * 0.62f));
        greeting = findViewById(R.id.greeting);
        btnWifi = findViewById(R.id.btnWifi);
        wallpaper = findViewById(R.id.wallpaper);
        scrim = findViewById(R.id.scrim);
        applyScrim(prefs.getInt("scrim_level", 0));
        updateWallpaper();
        handleWallpaperIntent(getIntent());

        grid = findViewById(R.id.grid);
        grid.setLayoutManager(new GridLayoutManager(this, COLUMNS));
        grid.setHasFixedSize(true);
        grid.setItemAnimator(null);
        grid.addItemDecoration(new DockDecoration(COLUMNS, density));
        grid.setLayoutAnimation(new LayoutAnimationController(
                AnimationUtils.loadAnimation(this, R.anim.tile_enter), 0.06f));
        adapter = new AppAdapter(this, this, COLUMNS);
        grid.setAdapter(adapter);
        launcherApps = (LauncherApps) getSystemService(Context.LAUNCHER_APPS_SERVICE);
        if (launcherApps != null) launcherApps.registerCallback(appsCallback, handler);

        // tvOS layout: 2-row dock sits at the bottom, giving maximum space for the wallpaper above.
        grid.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int h = b - t;
            int want = Math.max(0, h - (int) ((225 + 24) * density));
            if (grid.getPaddingTop() != want) {
                grid.setPadding(grid.getPaddingLeft(), want, grid.getPaddingRight(), grid.getPaddingBottom());
            }
        });

        // Keep the glass glued to its tile while the grid scrolls.
        grid.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                if (!glassShown) return;
                glassTargetY -= dy;
                if (springY.isRunning()) springY.animateToFinalPosition(glassTargetY);
                else glass.setTranslationY(glassTargetY);
            }
        });

        // Liquid feel: smooth, stable, non-bouncy springs on highlight position.
        springX = new SpringAnimation(glass, DynamicAnimation.TRANSLATION_X);
        springY = new SpringAnimation(glass, DynamicAnimation.TRANSLATION_Y);
        for (SpringAnimation s : new SpringAnimation[]{springX, springY}) {
            s.setSpring(new SpringForce().setStiffness(360f).setDampingRatio(SpringForce.DAMPING_RATIO_NO_BOUNCY));
        }

        View btnCalendar = findViewById(R.id.btnCalendar);
        View btnSettings = findViewById(R.id.btnSettings);
        btnCalendar.setOnClickListener(v -> showCalendar());
        btnWifi.setOnClickListener(v -> open(new Intent(Settings.ACTION_WIFI_SETTINGS)));
        btnSettings.setOnClickListener(v -> showSettings());
        isTopBarShowText = prefs.getBoolean("top_bar_show_text", true);
        applyTopBarStyle(isTopBarShowText);

        // Keep focus on the top bar at its ends and at the top: Android's focus finder would otherwise
        // jump to a tile far below when there is nothing in that direction.
        View.OnKeyListener pillKeys = (v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) return true;
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && v.getId() == R.id.btnCalendar) return true;
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && v.getId() == R.id.btnSettings) return true;
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                setDockPeek(false, true);
                int target = (lastFocused >= 0 && lastFocused < COLUMNS) ? lastFocused : 0;
                focusTile(target);
                return true;
            }
            return false;
        };
        btnCalendar.setOnKeyListener(pillKeys);
        btnWifi.setOnKeyListener(pillKeys);
        btnSettings.setOnKeyListener(pillKeys);

        // Hide the glass/hero and peek the dock when focus leaves the tiles.
        getWindow().getDecorView().getViewTreeObserver().addOnGlobalFocusChangeListener((oldF, newF) -> {
            boolean onTile = newF != null && newF.getId() == R.id.card;
            if (!onTile) {
                hideGlass();
                hideHero();
                setDockPeek(true, true);
            } else {
                setDockPeek(false, true);
            }
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleWallpaperIntent(intent);
    }

    /** Desde el PC: am start -n com.gathin.tvhome/.MainActivity --es fondo /sdcard/Pictures/Fondos/foto.jpg */
    private void handleWallpaperIntent(Intent intent) {
        if (intent == null) return;
        String accion = intent.getStringExtra(QuickMenu.EXTRA_ACCION);
        if (accion != null) {
            intent.removeExtra(QuickMenu.EXTRA_ACCION);
            // Esperar a que el inicio este en pantalla (llega desde el menu rapido sobre otra app).
            handler.postDelayed(() -> {
                hideQuickMenu(false);
                if (QuickMenu.ACCION_PERSONALIZAR.equals(accion)) {
                    if (settingsOverlay == null || settingsOverlay.getVisibility() != View.VISIBLE) showSettings();
                } else if (QuickMenu.ACCION_ENTRADAS.equals(accion)) {
                    showInputs();
                }
            }, 350);
        }
        String path = intent.getStringExtra("fondo");
        if (path == null || path.isEmpty()) return;
        intent.removeExtra("fondo");
        applyWallpaperFile(new File(path));
    }

    @Override
    public void onInputsTileClicked() {
        showInputs();
    }

    private boolean isInitialLaunch = true;

    @Override
    protected void onResume() {
        super.onResume();
        glassShown = false;
        glass.setAlpha(0f);
        heroShown = false;
        heroName.setAlpha(0f);
        ambient.setAlpha(0f);

        resumed = true;
        if (adapter.getItemCount() == 0) {
            appsDirty = false;
            adapter.reload();
            grid.scheduleLayoutAnimation();
        } else if (appsDirty) {
            reloadAppsNow();
        }

        updateGreeting();
        updateWifiLabel();
        updateWallpaper();

        handler.removeCallbacks(minuteTick);
        handler.postDelayed(minuteTick, MINUTE_MS);

        // Only move focus to top bar and set peek mode on initial cold launch
        if (isInitialLaunch) {
            isInitialLaunch = false;
            grid.post(() -> {
                View btn = findViewById(R.id.btnCalendar);
                if (btn != null) btn.requestFocus();
                setDockPeek(true, false);
            });
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        if (adapter.isMoving()) finishMove(true);
        handler.removeCallbacks(minuteTick);
        handler.removeCallbacks(reloadApps);
    }

    @Override
    protected void onDestroy() {
        if (launcherApps != null) launcherApps.unregisterCallback(appsCallback);
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        if (adapter != null && adapter.isMoving() && handleMoveKey(event)) return true;
        // Boton de engranaje del control: en esta TCL manda KEYCODE_NOTIFICATION (83); otros mandos, KEYCODE_SETTINGS.
        if (code == KeyEvent.KEYCODE_NOTIFICATION || code == KeyEvent.KEYCODE_SETTINGS) {
            if (android.util.Log.isLoggable("QuickMenuService", android.util.Log.DEBUG))
                android.util.Log.d("QuickMenuService", "launcher recibio engranaje action=" + event.getAction());
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) toggleQuickMenu();
            return true;
        }
        // Teclas multimedia sin remapear: Play/Pausa y botones de colores funcionan normal.
        return super.dispatchKeyEvent(event);
    }

    private boolean isPurpleOrMediaKey(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_DVR:
            case KeyEvent.KEYCODE_GUIDE:
            case KeyEvent.KEYCODE_BUTTON_1:
            case KeyEvent.KEYCODE_BUTTON_2:
            case KeyEvent.KEYCODE_BUTTON_3:
            case KeyEvent.KEYCODE_BUTTON_4:
            case KeyEvent.KEYCODE_PROG_RED:
            case KeyEvent.KEYCODE_PROG_GREEN:
            case KeyEvent.KEYCODE_PROG_YELLOW:
            case KeyEvent.KEYCODE_PROG_BLUE:
            case KeyEvent.KEYCODE_TV_MEDIA_CONTEXT_MENU:
            case KeyEvent.KEYCODE_LAST_CHANNEL:
            case 284:
            case 285:
            case 286:
            case 287:
                return true;
            default:
                return false;
        }
    }

    private void launchStremio() {
        try {
            Intent i = getPackageManager().getLeanbackLaunchIntentForPackage("com.stremio.one");
            if (i == null) i = getPackageManager().getLaunchIntentForPackage("com.stremio.one");
            if (i != null) {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                startActivity(i);
            }
        } catch (Exception ignored) {}
    }

    @Override
    public void onBackPressed() {
        if (quickOverlay != null && quickOverlay.getVisibility() == View.VISIBLE) {
            hideQuickMenu(true);
            return;
        }
        if (wallpaperOverlay != null && wallpaperOverlay.getVisibility() == View.VISIBLE) {
            hideWallpaperPicker();
            return;
        }
        if (settingsOverlay != null && settingsOverlay.getVisibility() == View.VISIBLE) {
            hideSettings();
            return;
        }
        if (calendarOverlay != null && calendarOverlay.getVisibility() == View.VISIBLE) {
            hideCalendar();
            return;
        }
        View focused = getCurrentFocus();
        if (focused != null && focused.getId() == R.id.card) {
            if (lastFocused >= COLUMNS) {
                // Return from apps grid to the dock
                focusTile(0);
            } else {
                // Return from dock to top bar (peek mode, full photo view)
                View btn = findViewById(R.id.btnCalendar);
                if (btn != null) btn.requestFocus();
            }
        }
    }

    // ---- Calendar Overlay ------------------------------------------------------------------------

    private View calendarOverlay;
    private TextView tvCalMonthYear, tvCalSubtitle;
    private TableLayout calGridTable;
    private int calYear = 2026, calMonth = Calendar.OCTOBER;

    private static final class CalEvent {
        final String badge;
        final String title;
        final int color;
        CalEvent(String badge, String title, int color) {
            this.badge = badge;
            this.title = title;
            this.color = color;
        }
    }
    private static final Map<Integer, CalEvent> OCT_EVENTS = new HashMap<>();

    private void showCalendar() {
        if (calendarOverlay == null) {
            calendarOverlay = findViewById(R.id.calendarOverlay);
            tvCalMonthYear = findViewById(R.id.tvCalMonthYear);
            tvCalSubtitle = findViewById(R.id.tvCalSubtitle);
            calGridTable = findViewById(R.id.calGridTable);
            findViewById(R.id.btnCalClose).setOnClickListener(v -> hideCalendar());
            findViewById(R.id.btnCalPrev).setOnClickListener(v -> {
                calMonth--;
                if (calMonth < 0) { calMonth = 11; calYear--; }
                renderCalendar();
                v.requestFocus();
            });
            findViewById(R.id.btnCalNext).setOnClickListener(v -> {
                calMonth++;
                if (calMonth > 11) { calMonth = 0; calYear++; }
                renderCalendar();
                v.requestFocus();
            });
            findViewById(R.id.btnCalToday).setOnClickListener(v -> {
                Calendar c = Calendar.getInstance();
                calYear = c.get(Calendar.YEAR);
                calMonth = c.get(Calendar.MONTH);
                renderCalendar();
                v.requestFocus();
            });
        }
        setBehindFocusable(false);

        Calendar c = Calendar.getInstance();
        calYear = c.get(Calendar.YEAR);
        calMonth = c.get(Calendar.MONTH);
        renderCalendar();
        calendarOverlay.setAlpha(0f);
        calendarOverlay.setVisibility(View.VISIBLE);
        calendarOverlay.animate().alpha(1f).setDuration(220).start();
    }

    private void hideCalendar() {
        if (calendarOverlay == null || calendarOverlay.getVisibility() != View.VISIBLE) return;
        calendarOverlay.animate().alpha(0f).setDuration(180).withEndAction(() -> {
            calendarOverlay.setVisibility(View.GONE);
            setBehindFocusable(true);
            View btn = findViewById(R.id.btnCalendar);
            if (btn != null) btn.requestFocus();
        }).start();
    }

    private void renderCalendar() {
        Calendar cal = Calendar.getInstance();
        int todayYear = cal.get(Calendar.YEAR);
        int todayMonth = cal.get(Calendar.MONTH);
        int todayDay = cal.get(Calendar.DAY_OF_MONTH);

        cal.set(Calendar.YEAR, calYear);
        cal.set(Calendar.MONTH, calMonth);
        cal.set(Calendar.DAY_OF_MONTH, 1);

        SimpleDateFormat sdf = new SimpleDateFormat("MMMM yyyy", Locale.getDefault());
        tvCalMonthYear.setText(sdf.format(cal.getTime()));
        tvCalSubtitle.setText(todayDay + " " + new SimpleDateFormat("MMMM", Locale.getDefault()).format(cal.getTime()).toUpperCase(Locale.getDefault()) + " — Sin eventos");

        calGridTable.removeAllViews();

        int firstDayOfWeek = cal.get(Calendar.DAY_OF_WEEK) - 1; // 0=Sunday
        int daysInMonth = cal.getActualMaximum(Calendar.DAY_OF_MONTH);

        Calendar prevCal = (Calendar) cal.clone();
        prevCal.add(Calendar.MONTH, -1);
        int daysInPrevMonth = prevCal.getActualMaximum(Calendar.DAY_OF_MONTH);

        int dayCounter = 1;
        int nextMonthDayCounter = 1;
        View viewToFocus = null;

        for (int row = 0; row < 5; row++) {
            TableRow tr = new TableRow(this);
            TableLayout.LayoutParams trLp = new TableLayout.LayoutParams(
                    TableLayout.LayoutParams.MATCH_PARENT, 0, 1f);
            tr.setLayoutParams(trLp);

            for (int col = 0; col < 7; col++) {
                View cell = getLayoutInflater().inflate(R.layout.item_cal_day, tr, false);
                TextView tvDayNum = cell.findViewById(R.id.tvDayNum);
                View dotToday = cell.findViewById(R.id.dotToday);
                View eventBadge = cell.findViewById(R.id.eventBadge);
                View eventDot = cell.findViewById(R.id.eventDot);
                TextView eventText = cell.findViewById(R.id.eventText);

                TableRow.LayoutParams cellLp = new TableRow.LayoutParams(0, TableRow.LayoutParams.MATCH_PARENT, 1f);
                cell.setLayoutParams(cellLp);

                int cellIndex = row * 7 + col;
                if (cellIndex < firstDayOfWeek) {
                    int pDay = daysInPrevMonth - (firstDayOfWeek - 1 - cellIndex);
                    tvDayNum.setText(String.valueOf(pDay));
                    tvDayNum.setTextColor(0x38FFFFFF);
                    cell.setAlpha(0.35f);
                    cell.setFocusable(false);
                    cell.setClickable(false);
                } else if (dayCounter <= daysInMonth) {
                    final int d = dayCounter;
                    tvDayNum.setText(String.valueOf(d));
                    cell.setFocusable(true);
                    cell.setClickable(true);
                    if (row == 0) {
                        cell.setNextFocusUpId(R.id.btnCalToday);
                    }
                    boolean isToday = (calYear == todayYear && calMonth == todayMonth && d == todayDay);
                    if (isToday) {
                        dotToday.setVisibility(View.VISIBLE);
                        dotToday.setBackgroundColor(0xFF38BDF8);
                        tvDayNum.setTextColor(0xFF38BDF8);
                        viewToFocus = cell;
                    }

                    if (calYear == 2026 && calMonth == Calendar.OCTOBER && OCT_EVENTS.containsKey(d)) {
                        CalEvent ev = OCT_EVENTS.get(d);
                        eventBadge.setVisibility(View.VISIBLE);
                        eventDot.setBackgroundColor(ev.color);
                        eventText.setText(ev.badge);
                        eventText.setTextColor(ev.color);
                    }

                    cell.setOnFocusChangeListener((v, hasFocus) -> {
                        if (hasFocus) {
                            if (calYear == 2026 && calMonth == Calendar.OCTOBER && OCT_EVENTS.containsKey(d)) {
                                tvCalSubtitle.setText(OCT_EVENTS.get(d).title);
                                tvCalSubtitle.setTextColor(OCT_EVENTS.get(d).color);
                            } else {
                                tvCalSubtitle.setText(d + " " + sdf.format(cal.getTime()).toUpperCase(Locale.getDefault()) + " — Sin eventos");
                                tvCalSubtitle.setTextColor(0xFF38BDF8);
                            }
                        }
                    });

                    dayCounter++;
                } else {
                    tvDayNum.setText(String.valueOf(nextMonthDayCounter++));
                    tvDayNum.setTextColor(0x38FFFFFF);
                    cell.setAlpha(0.35f);
                    cell.setFocusable(false);
                    cell.setClickable(false);
                }

                tr.addView(cell);
            }
            calGridTable.addView(tr);
        }

        if (viewToFocus != null) {
            final View f = viewToFocus;
            f.post(f::requestFocus);
        }
    }



    private void setDockPeek(boolean peek, boolean animate) {
        if (isDockPeeking == peek && dockPeekAnimator == null) return;
        isDockPeeking = peek;
        final float targetY = peek ? peekOffset : 0f;
        if (peek) {
            grid.scrollToPosition(0);
        }

        if (dockPeekAnimator != null) {
            dockPeekAnimator.cancel();
            dockPeekAnimator = null;
        }

        if (!animate) {
            grid.setTranslationY(targetY);
            return;
        }

        final float startY = grid.getTranslationY();
        if (Math.abs(startY - targetY) < 1f) return;

        dockPeekAnimator = ValueAnimator.ofFloat(startY, targetY);
        dockPeekAnimator.setDuration(peek ? 240 : 260);
        dockPeekAnimator.setInterpolator(new DecelerateInterpolator(1.8f));
        dockPeekAnimator.addUpdateListener(anim -> {
            grid.setTranslationY((float) anim.getAnimatedValue());
        });
        dockPeekAnimator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                dockPeekAnimator = null;
                if (!isDockPeeking) {
                    RecyclerView.ViewHolder vh = grid.findViewHolderForAdapterPosition(lastFocused);
                    if (vh != null) {
                        View card = vh.itemView.findViewById(R.id.card);
                        if (card != null && card.isFocused()) {
                            onTileFocused(lastFocused, card);
                        }
                    }
                }
            }
        });
        dockPeekAnimator.start();
    }

    // ---- glass highlight -------------------------------------------------------------------------

    @Override
    public void onTileFocused(int position, View card) {
        lastFocused = position;
        // Tile rect in root coordinates, normalized by subtracting current grid translation.
        Rect r = new Rect(0, 0, card.getWidth(), card.getHeight());
        root.offsetDescendantRectToMyCoords(card, r);
        float pad = 6f * density;        // matches GlassView's glow inset
        float w = card.getWidth() * AppAdapter.FOCUS_SCALE + 2 * pad;
        float h = card.getHeight() * AppAdapter.FOCUS_SCALE + 2 * pad;
        float x = r.exactCenterX() - w / 2f;
        float y = r.exactCenterY() - h / 2f - grid.getTranslationY();

        ViewGroup.LayoutParams lp = glass.getLayoutParams();
        if (lp.width != (int) w || lp.height != (int) h) {
            lp.width = (int) w;
            lp.height = (int) h;
            glass.setLayoutParams(lp);
            glass.setRadius(16f * density * AppAdapter.FOCUS_SCALE + pad);
        }
        glassTargetX = x;
        glassTargetY = y;
        if (!glassShown) {
            springX.cancel();
            springY.cancel();
            glass.setTranslationX(x);
            glass.setTranslationY(y);
            glass.animate().alpha(1f).setDuration(180).start();
            glassShown = true;
        } else {
            springX.animateToFinalPosition(x);
            springY.animateToFinalPosition(y);
        }
        View item = (View) card.getParent();
        int row = position / COLUMNS;
        if (row == 0) {
            // Row 0 (Favorites Bar): smoothly park grid at top padding
            RecyclerView.ViewHolder vh0 = grid.findViewHolderForAdapterPosition(0);
            int dockTop = (vh0 != null) ? vh0.itemView.getTop() : item.getTop();
            int dy = dockTop - (int) (6 * density) - grid.getPaddingTop();
            if (Math.abs(dy) > 1) grid.smoothScrollBy(0, dy);
        } else {
            // Row 1+ (Stremio shelf and All Apps): smooth, natural scroll without violent jumps
            Rect want = new Rect(0, -(int) (12 * density), item.getWidth(), item.getHeight() + (int) (26 * density));
            grid.requestChildRectangleOnScreen(item, want, false);
        }
        showHero(position, 0f);
    }

    // ---- top shelf & ambient ---------------------------------------------------------------------

    private void showHero(int position, float dockTopInRoot) {
        if (heroName != null) {
            heroName.setVisibility(View.GONE);
        }
        int color = adapter.ambientColorAt(position);
        if (!heroShown) {
            setAmbient(color);
            ambient.animate().alpha(1f).setDuration(600).start();
            heroShown = true;
        } else if (color != ambientColor) {
            ambient.animate().alpha(0.35f).setDuration(200).withEndAction(() -> {
                setAmbient(color);
                ambient.animate().alpha(1f).setDuration(500).start();
            }).start();
        }
    }

    private void setAmbient(int color) {
        ambientColor = color;
        int c = color & 0x00FFFFFF;
        ambientGlow.setColors(new int[]{0x5C000000 | c, 0x26000000 | c, 0x00000000 | c});
    }

    private void hideHero() {
        if (heroName != null) {
            heroName.setVisibility(View.GONE);
        }
        if (!heroShown) return;
        heroShown = false;
        ambient.animate().alpha(0f).setDuration(300).start();
    }

    private void hideGlass() {
        if (!glassShown) return;
        glassShown = false;
        glass.animate().alpha(0f).setDuration(160).start();
    }

    // ---- navigation ------------------------------------------------------------------------------

    @Override
    public boolean onTileVerticalKey(int position, int keyCode) {
        int count = adapter.getItemCount();
        int target;
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            if (position < COLUMNS) return false;          // dock row: let focus move to the top bar
            target = position - COLUMNS;
        } else {
            int lastRowStart = ((count - 1) / COLUMNS) * COLUMNS;
            if (position >= lastRowStart) return true;     // already on the last row: stay put
            target = Math.min(position + COLUMNS, count - 1);
        }
        focusTile(target);
        return true;
    }

    private void focusTile(int position) {
        if (adapter.getItemCount() == 0) return;
        final int pos = Math.max(0, Math.min(position, adapter.getItemCount() - 1));
        RecyclerView.ViewHolder vh = grid.findViewHolderForAdapterPosition(pos);
        if (vh != null) {
            vh.itemView.findViewById(R.id.card).requestFocus();
            return;
        }
        // Not laid out yet: scroll there, then focus once the scroll settles.
        grid.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView rv, int newState) {
                if (newState != RecyclerView.SCROLL_STATE_IDLE) return;
                rv.removeOnScrollListener(this);
                RecyclerView.ViewHolder h = rv.findViewHolderForAdapterPosition(pos);
                View target = h != null ? h.itemView.findViewById(R.id.card) : rv.getChildAt(0);
                if (target != null) target.requestFocus();
            }
        });
        grid.smoothScrollToPosition(pos);
    }

    // ---- top bar ---------------------------------------------------------------------------------

    private void updateGreeting() {
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        int res;
        if (hour < 5) res = R.string.good_night;
        else if (hour < 12) res = R.string.good_morning;
        else if (hour < 17) res = R.string.good_afternoon;
        else if (hour < 22) res = R.string.good_evening;
        else res = R.string.good_night;
        greeting.setText(res);
    }

    private void updateWallpaper() {
        SharedPreferences prefs = getSharedPreferences("tvhome_prefs", MODE_PRIVATE);
        String themePref = prefs.getString("wallpaper_theme", "auto");
        if ("custom".equals(themePref) && wallpaper != null) {
            File f = WallpaperStore.customFile(this);
            if (f.isFile()) {
                long stamp = f.lastModified() ^ f.length();
                if (currentWallpaperRes != -1 || stamp != customWallpaperStamp) {
                    Bitmap b = WallpaperStore.loadCustom(this);
                    if (b != null) {
                        currentWallpaperRes = -1;
                        customWallpaperStamp = stamp;
                        wallpaper.animate().cancel();
                        wallpaper.setImageBitmap(b);
                        wallpaper.setAlpha(1f);
                    }
                }
                if (currentWallpaperRes == -1) return;
            }
            themePref = "auto"; // la foto ya no esta: vuelve a la caricatura
        }
        boolean isDay;
        if ("day".equals(themePref)) {
            isDay = true;
        } else if ("night".equals(themePref)) {
            isDay = false;
        } else {
            Calendar now = Calendar.getInstance();
            int hour = now.get(Calendar.HOUR_OF_DAY);
            int minute = now.get(Calendar.MINUTE);
            int timeInMinutes = hour * 60 + minute;
            // Day cycle: 07:00 (420 min) to 19:30 (1170 min)
            isDay = (timeInMinutes >= 420 && timeInMinutes < 1170);
        }
        int targetRes = isDay ? R.drawable.wallpaper_day : R.drawable.wallpaper_night;

        if (wallpaper == null) return;

        if (currentWallpaperRes == 0) {
            currentWallpaperRes = targetRes;
            wallpaper.setImageResource(targetRes);
            wallpaper.setAlpha(1f);
        } else if (currentWallpaperRes != targetRes) {
            currentWallpaperRes = targetRes;
            wallpaper.animate().alpha(0f).setDuration(400).withEndAction(() -> {
                wallpaper.setImageResource(targetRes);
                wallpaper.animate().alpha(1f).setDuration(600).start();
            }).start();
        }
    }

    /** Shows the Wi-Fi network name on the button when we can read it, otherwise the connection type. */
    private void updateWifiLabel() {
        if (!isTopBarShowText) {
            if (btnWifi != null) btnWifi.setText("");
            return;
        }
        String text = getString(R.string.wifi);
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            Network net = cm != null ? cm.getActiveNetwork() : null;
            NetworkCapabilities caps = net != null ? cm.getNetworkCapabilities(net) : null;
            if (caps == null) {
                text = getString(R.string.offline);
            } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                text = getString(R.string.ethernet);
            } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                WifiInfo info = wm != null ? wm.getConnectionInfo() : null;
                String ssid = info != null ? info.getSSID() : null;
                if (ssid != null) {
                    ssid = ssid.replace("\"", "").trim();
                    if (!ssid.isEmpty() && !ssid.contains("unknown") && !ssid.equals("0x")) text = ssid;
                }
            }
        } catch (Exception ignored) {
        }
        if (btnWifi != null) btnWifi.setText(text);
    }

    // ---- menu rapido (boton de engranaje) --------------------------------------------------------

    private boolean anyPanelOpen() {
        return (settingsOverlay != null && settingsOverlay.getVisibility() == View.VISIBLE)
                || (calendarOverlay != null && calendarOverlay.getVisibility() == View.VISIBLE)
                || (wallpaperOverlay != null && wallpaperOverlay.getVisibility() == View.VISIBLE);
    }

    private void toggleQuickMenu() {
        if (quickOverlay != null && quickOverlay.getVisibility() == View.VISIBLE) {
            hideQuickMenu(true);
        } else if (anyPanelOpen()) {
            onBackPressed(); // con otro panel abierto, el engranaje lo cierra primero
        } else {
            showQuickMenu();
        }
    }

    private void showQuickMenu() {
        if (android.util.Log.isLoggable("QuickMenuService", android.util.Log.DEBUG))
            android.util.Log.d("QuickMenuService", "launcher abre su menu (el servicio no esta activo)");
        if (quickOverlay == null) {
            quickOverlay = findViewById(R.id.quickOverlay);
            quickItems = findViewById(R.id.quickItems);
        }
        View first = QuickMenu.populate(this, quickOverlay, () -> hideQuickMenu(false));

        setBehindFocusable(false);
        View panel = findViewById(R.id.quickPanel);
        quickOverlay.setVisibility(View.VISIBLE);
        quickOverlay.setAlpha(0f);
        panel.setTranslationX(60 * density);
        quickOverlay.animate().alpha(1f).setDuration(160).start();
        panel.animate().translationX(0f).setDuration(220).setInterpolator(new DecelerateInterpolator()).start();
        first.requestFocus();
    }

    private void hideQuickMenu(boolean animate) {
        if (quickOverlay == null || quickOverlay.getVisibility() != View.VISIBLE) return;
        Runnable end = () -> {
            quickOverlay.setVisibility(View.GONE);
            setBehindFocusable(true);
        };
        if (animate) {
            quickOverlay.animate().alpha(0f).setDuration(140).withEndAction(() -> {
                end.run();
                View btn = findViewById(R.id.btnSettings);
                if (btn != null && getCurrentFocus() == null) btn.requestFocus();
            }).start();
        } else {
            quickOverlay.animate().cancel();
            end.run();
        }
    }

    private void open(Intent i) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(i);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "No disponible en esta TV", Toast.LENGTH_SHORT).show();
        }
    }

    /** Dropdown menu under the Inputs pill: HDMI ports (with connection state), AV and Live TV. */
    // ---- mover apps con el control ------------------------------------------------------------------

    @Override
    public void onTileLongPressed(int position, View card) {
        View panel = getLayoutInflater().inflate(R.layout.popup_inputs, root, false);
        LinearLayout rows = panel.findViewById(R.id.rows);
        final PopupWindow popup = new PopupWindow(panel, (int) (260 * density), ViewGroup.LayoutParams.WRAP_CONTENT, true);
        popup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));   // Atras lo cierra
        popup.setOutsideTouchable(true);
        popup.setAnimationStyle(0);
        popup.setElevation(0f);
        String name = adapter.labelAt(position);
        addInputRow(rows, popup, R.drawable.ic_move, "Mover " + name, -1, () -> startMove(position));
        if (!adapter.isInputsAt(position)) {
            addInputRow(rows, popup, R.drawable.ic_info, getString(R.string.app_info), -1, () -> adapter.openAppInfo(position));
        }
        panel.setAlpha(0f);
        popup.showAtLocation(root, Gravity.CENTER, 0, 0);
        panel.animate().alpha(1f).setDuration(180).start();
        rows.getChildAt(0).requestFocus();
    }

    private void startMove(int position) {
        adapter.startMove(position);
        grid.post(() -> focusTile(position));
        Toast.makeText(this, R.string.move_hint, Toast.LENGTH_LONG).show();
    }

    private void finishMove(boolean keep) {
        ComponentName moved = adapter.componentAt(adapter.movingPosition());
        adapter.endMove(keep);
        if (appsDirty) reloadAppsNow();
        int pos = moved != null ? adapter.positionOf(moved) : -1;
        if (pos >= 0) {
            lastFocused = pos;
            grid.post(() -> focusTile(pos));
        }
    }

    /** Con un mosaico en modo mover: flechas lo cambian de sitio, OK lo deja, Atras cancela. */
    private boolean handleMoveKey(KeyEvent event) {
        int code = event.getKeyCode();
        int pos = adapter.movingPosition();
        int count = adapter.getItemCount();
        int target;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT: target = pos - 1; break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: target = pos + 1; break;
            case KeyEvent.KEYCODE_DPAD_UP: target = pos - COLUMNS; break;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                // En la penultima fila, bajar lleva al ultimo mosaico aunque la ultima fila este incompleta.
                target = pos / COLUMNS < (count - 1) / COLUMNS ? Math.min(pos + COLUMNS, count - 1) : pos;
                break;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BACK:
                if (event.getAction() == KeyEvent.ACTION_UP) finishMove(code != KeyEvent.KEYCODE_BACK);
                return true;
            default:
                return false;
        }
        if (event.getAction() != KeyEvent.ACTION_DOWN) return true;
        if (target < 0 || target >= count || target == pos) return true;
        int now = adapter.moveTo(target);
        lastFocused = now;
        grid.post(() -> focusTile(now));
        return true;
    }

    private void showInputs() {
        View panel = getLayoutInflater().inflate(R.layout.popup_inputs, root, false);
        LinearLayout rows = panel.findViewById(R.id.rows);

        int width = (int) (240 * density);
        final PopupWindow popup = new PopupWindow(panel, width, ViewGroup.LayoutParams.WRAP_CONTENT, true);
        popup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));   // needed for Back to dismiss
        popup.setOutsideTouchable(true);
        popup.setAnimationStyle(0);
        popup.setElevation(0f);

        TvInputManager tim = (TvInputManager) getSystemService(TV_INPUT_SERVICE);
        boolean sawNonHdmi = false;
        if (tim != null) {
            List<TvInputInfo> inputs = new ArrayList<>(tim.getTvInputList());
            // HDMI ports first in port order, then AV and the rest.
            Collections.sort(inputs, (a, b) -> {
                boolean ha = a.getType() == TvInputInfo.TYPE_HDMI, hb = b.getType() == TvInputInfo.TYPE_HDMI;
                if (ha != hb) return ha ? -1 : 1;
                return String.valueOf(a.loadLabel(this)).compareToIgnoreCase(String.valueOf(b.loadLabel(this)));
            });
            for (TvInputInfo info : inputs) {
                if (!info.isPassthroughInput()) continue;
                CharSequence l = info.loadLabel(this);
                String label = l == null ? info.getId() : l.toString();
                boolean hdmi = info.getType() == TvInputInfo.TYPE_HDMI;
                if (hdmi && !label.toUpperCase().contains("HDMI")) label = "HDMI " + label;
                final String id = info.getId();
                int state = tim.getInputState(id);
                if (!hdmi && rows.getChildCount() > 0 && !sawNonHdmi) addSeparator(rows);
                if (!hdmi) sawNonHdmi = true;
                addInputRow(rows, popup, hdmi ? R.drawable.ic_input : R.drawable.ic_av, label, state,
                        () -> open(new Intent(Intent.ACTION_VIEW).setDataAndType(
                                TvContract.buildChannelUriForPassthroughInput(id), "vnd.android.cursor.item/channel")));
            }
        }
        Intent liveTv = liveTvPkg.isEmpty() ? null : getPackageManager().getLeanbackLaunchIntentForPackage(liveTvPkg);
        if (liveTv != null) {
            if (rows.getChildCount() > 0) addSeparator(rows);
            addInputRow(rows, popup, R.drawable.ic_livetv, getString(R.string.live_tv), -1, () -> open(liveTv));
        }
        if (rows.getChildCount() == 0) {
            Toast.makeText(this, R.string.no_inputs, Toast.LENGTH_SHORT).show();
            return;
        }

        // Drop in: fade and unfold from the top edge.
        panel.setAlpha(0f);
        panel.setPivotY(0f);
        panel.setScaleY(0.92f);
        panel.setTranslationY(-8 * density);
        popup.showAtLocation(root, Gravity.CENTER, 0, 0);
        panel.animate().alpha(1f).scaleY(1f).translationY(0f).setDuration(220)
                .setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f)).start();
        rows.getChildAt(0).requestFocus();
    }

    private void addSeparator(LinearLayout rows) {
        View line = new View(this);
        line.setBackgroundColor(0x1FFFFFFF);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (int) density);
        int m = (int) (6 * density), h = (int) (12 * density);
        lp.setMargins(h, m, h, m);
        rows.addView(line, lp);
    }

    private void addInputRow(LinearLayout rows, PopupWindow popup, int iconRes, String title, int state, Runnable action) {
        View row = getLayoutInflater().inflate(R.layout.item_input, rows, false);
        ((ImageView) row.findViewById(R.id.icon)).setImageResource(iconRes);
        ((TextView) row.findViewById(R.id.title)).setText(title);
        TextView status = row.findViewById(R.id.status);
        View dot = row.findViewById(R.id.dot);
        // This TV reports "standby" for every port whether or not something is plugged in, so only
        // definite states are shown.
        if (state == TvInputManager.INPUT_STATE_CONNECTED) {
            status.setText(R.string.connected);
            dot.setVisibility(View.VISIBLE);
        } else if (state == TvInputManager.INPUT_STATE_DISCONNECTED) {
            status.setText(R.string.not_connected);
            dot.setVisibility(View.GONE);
        } else {
            status.setVisibility(View.GONE);
            dot.setVisibility(View.GONE);
        }
        row.setOnClickListener(v -> {
            popup.dismiss();
            action.run();
        });
        rows.addView(row);
    }

    // ---- Settings & Top Bar Preferences ----------------------------------------------------------

    private void updatePeekOffset() {
        if ("none".equals(peekDepthPref)) {
            peekOffset = 0f;
        } else if ("balanced".equals(peekDepthPref)) {
            peekOffset = 140f * density;
        } else {
            peekOffset = 220f * density; // default: ultra low peek (wallpaper takes ~95% of screen)
        }
    }

    private void applyTopBarStyle(boolean showText) {
        isTopBarShowText = showText;
        TextView btnCalendar = findViewById(R.id.btnCalendar);
        TextView btnSettings = findViewById(R.id.btnSettings);

        int padStart = (int) ((showText ? 16 : 11) * density);
        int padEnd = (int) ((showText ? 20 : 11) * density);
        int drawPad = (int) ((showText ? 9 : 0) * density);

        TextView[] pills = new TextView[]{btnCalendar, btnWifi, btnSettings};
        for (TextView p : pills) {
            if (p != null) {
                p.setPadding(padStart, 0, padEnd, 0);
                p.setCompoundDrawablePadding(drawPad);
            }
        }

        if (btnCalendar != null) btnCalendar.setText(showText ? "Calendario" : "");
        if (btnSettings != null) btnSettings.setText(showText ? getString(R.string.settings) : "");
        updateWifiLabel();
    }

    /** Con un panel abierto, nada de lo que queda detras (apps, lista y barra superior) puede tomar el foco. */
    private void setBehindFocusable(boolean on) {
        grid.setDescendantFocusability(on ? ViewGroup.FOCUS_AFTER_DESCENDANTS : ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        grid.setFocusable(on);
        ((ViewGroup) findViewById(R.id.topButtons)).setDescendantFocusability(
                on ? ViewGroup.FOCUS_AFTER_DESCENDANTS : ViewGroup.FOCUS_BLOCK_DESCENDANTS);
    }

    private void showSettings() {
        if (settingsOverlay == null) {
            settingsOverlay = findViewById(R.id.settingsOverlay);
            findViewById(R.id.btnSettingsClose).setOnClickListener(v -> hideSettings());

            btnTopStyleText = findViewById(R.id.btnTopStyleText);
            btnTopStyleIcon = findViewById(R.id.btnTopStyleIcon);
            btnPeekUltra = findViewById(R.id.btnPeekUltra);
            btnPeekBalanced = findViewById(R.id.btnPeekBalanced);
            btnPeekNone = findViewById(R.id.btnPeekNone);
            btnWallAuto = findViewById(R.id.btnWallAuto);
            btnWallDay = findViewById(R.id.btnWallDay);
            btnWallNight = findViewById(R.id.btnWallNight);
            btnWallCustom = findViewById(R.id.btnWallCustom);
            btnWallCustom.setOnClickListener(v -> showWallpaperPicker());
            btnDim = new TextView[]{findViewById(R.id.btnDim1), findViewById(R.id.btnDim2),
                    findViewById(R.id.btnDim3), findViewById(R.id.btnDim4)};
            for (int i = 0; i < btnDim.length; i++) {
                final int level = i;
                btnDim[i].setOnClickListener(v -> setScrimLevel(level));
            }

            btnTopStyleText.setOnClickListener(v -> setTopBarStyle(true));
            btnTopStyleIcon.setOnClickListener(v -> setTopBarStyle(false));

            btnPeekUltra.setOnClickListener(v -> setPeekDepth("ultra"));
            btnPeekBalanced.setOnClickListener(v -> setPeekDepth("balanced"));
            btnPeekNone.setOnClickListener(v -> setPeekDepth("none"));

            btnWallAuto.setOnClickListener(v -> setWallpaperTheme("auto"));
            btnWallDay.setOnClickListener(v -> setWallpaperTheme("day"));
            btnWallNight.setOnClickListener(v -> setWallpaperTheme("night"));

            findViewById(R.id.btnSysSettings).setOnClickListener(v -> open(new Intent(Settings.ACTION_SETTINGS)));
            findViewById(R.id.btnSysWifi).setOnClickListener(v -> open(new Intent(Settings.ACTION_WIFI_SETTINGS)));
            findViewById(R.id.btnSysApps).setOnClickListener(v -> open(new Intent(Settings.ACTION_MANAGE_ALL_APPLICATIONS_SETTINGS)));
            // Volver al orden de fabrica pide un segundo OK (3 s) para no perder el orden propio sin querer.
            TextView btnReset = findViewById(R.id.btnResetOrder);
            final boolean[] armed = {false};
            Runnable unarm = () -> {
                armed[0] = false;
                btnReset.setText(R.string.reset_order);
            };
            btnReset.setOnClickListener(v -> {
                handler.removeCallbacks(unarm);
                if (!adapter.hasCustomOrder()) {
                    unarm.run();
                    Toast.makeText(this, R.string.reset_order_none, Toast.LENGTH_SHORT).show();
                } else if (armed[0]) {
                    unarm.run();
                    adapter.resetOrder();
                    Toast.makeText(this, R.string.reset_order_done, Toast.LENGTH_SHORT).show();
                } else {
                    armed[0] = true;
                    btnReset.setText(R.string.reset_order_confirm);
                    handler.postDelayed(unarm, 5000);
                }
            });
        }

        updateSettingsUI();
        // Igual que el calendario: con el panel abierto, el foco no puede bajar a las apps de detrás.
        setBehindFocusable(false);
        settingsOverlay.setVisibility(View.VISIBLE);
        settingsOverlay.setAlpha(0f);
        settingsOverlay.animate().alpha(1f).setDuration(220).start();
        findViewById(R.id.btnSettingsClose).requestFocus();
    }

    private void hideSettings() {
        if (settingsOverlay == null || settingsOverlay.getVisibility() != View.VISIBLE) return;
        settingsOverlay.animate().alpha(0f).setDuration(180).withEndAction(() -> {
            settingsOverlay.setVisibility(View.GONE);
            setBehindFocusable(true);
            View btn = findViewById(R.id.btnSettings);
            if (btn != null) btn.requestFocus();
        }).start();
    }

    private void updateSettingsUI() {
        if (btnTopStyleText == null) return;
        btnTopStyleText.setSelected(isTopBarShowText);
        btnTopStyleIcon.setSelected(!isTopBarShowText);

        btnPeekUltra.setSelected("ultra".equals(peekDepthPref));
        btnPeekBalanced.setSelected("balanced".equals(peekDepthPref));
        btnPeekNone.setSelected("none".equals(peekDepthPref));

        String wTheme = getSharedPreferences("tvhome_prefs", MODE_PRIVATE).getString("wallpaper_theme", "auto");
        btnWallAuto.setSelected("auto".equals(wTheme));
        btnWallDay.setSelected("day".equals(wTheme));
        btnWallNight.setSelected("night".equals(wTheme));
        btnWallCustom.setSelected("custom".equals(wTheme) && WallpaperStore.hasCustom(this));
        int dim = getSharedPreferences("tvhome_prefs", MODE_PRIVATE).getInt("scrim_level", 0);
        for (int i = 0; i < btnDim.length; i++) btnDim[i].setSelected(i == dim);
    }

    // ---- oscurecer el fondo ----------------------------------------------------------------------

    private void setScrimLevel(int level) {
        getSharedPreferences("tvhome_prefs", MODE_PRIVATE).edit().putInt("scrim_level", level).apply();
        applyScrim(level);
        updateSettingsUI();
    }

    private void applyScrim(int level) {
        if (scrim == null) return;
        int a = SCRIM_ALPHA[Math.max(0, Math.min(SCRIM_ALPHA.length - 1, level))];
        scrim.setBackgroundColor(a << 24);
    }

    // ---- fondo propio ----------------------------------------------------------------------------

    private void showWallpaperPicker() {
        if (wallpaperOverlay == null) {
            wallpaperOverlay = findViewById(R.id.wallpaperOverlay);
            wallGrid = findViewById(R.id.wallGrid);
            wallPickInfo = findViewById(R.id.wallPickInfo);
            wallEmpty = findViewById(R.id.wallEmpty);
            wallGrid.setLayoutManager(new GridLayoutManager(this, 4));
            wallAdapter = new WallpaperPickerAdapter(this::applyWallpaperFile);
            wallGrid.setAdapter(wallAdapter);
            findViewById(R.id.btnWallPickClose).setOnClickListener(v -> hideWallpaperPicker());
        }
        if (settingsOverlay != null) {
            ((ViewGroup) settingsOverlay).setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            settingsOverlay.setFocusable(false);
        }
        wallpaperOverlay.setVisibility(View.VISIBLE);
        wallpaperOverlay.setAlpha(0f);
        wallpaperOverlay.animate().alpha(1f).setDuration(200).start();
        findViewById(R.id.btnWallPickClose).requestFocus();
        if (checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            wallPickInfo.setText("Hace falta permiso para leer las fotos…");
            requestPermissions(new String[]{android.Manifest.permission.READ_EXTERNAL_STORAGE}, REQ_READ_IMAGES);
            return;
        }
        loadWallpaperList();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_READ_IMAGES || wallpaperOverlay == null) return;
        if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            loadWallpaperList();
        } else {
            wallPickInfo.setText("Sin permiso no puedo ver las fotos. Vuelve a intentarlo y elige «Permitir».");
        }
    }

    private void loadWallpaperList() {
        wallPickInfo.setText("Buscando fotos en la TV y en memorias USB…");
        wallEmpty.setVisibility(View.GONE);
        new Thread(() -> {
            List<File> found = WallpaperStore.findImages();
            runOnUiThread(() -> {
                if (wallpaperOverlay == null || wallpaperOverlay.getVisibility() != View.VISIBLE) return;
                wallAdapter.setFiles(found);
                if (found.isEmpty()) {
                    wallPickInfo.setText("Busqué en Imágenes, DCIM, Descargas y memorias USB");
                    wallEmpty.setVisibility(View.VISIBLE);
                } else {
                    wallPickInfo.setText(found.size() + (found.size() == 1 ? " foto" : " fotos")
                            + " · Imágenes, DCIM, Descargas y memorias USB · OK para usarla de fondo");
                    wallGrid.post(() -> {
                        RecyclerView.ViewHolder vh = wallGrid.findViewHolderForAdapterPosition(0);
                        if (vh != null) vh.itemView.requestFocus();
                    });
                }
            });
        }).start();
    }

    private void hideWallpaperPicker() {
        if (wallpaperOverlay == null || wallpaperOverlay.getVisibility() != View.VISIBLE) return;
        wallpaperOverlay.animate().alpha(0f).setDuration(160).withEndAction(() -> {
            wallpaperOverlay.setVisibility(View.GONE);
            wallAdapter.setFiles(new ArrayList<>());
            wallAdapter.release();
            if (settingsOverlay != null) {
                ((ViewGroup) settingsOverlay).setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
                settingsOverlay.setFocusable(true);
                if (btnWallCustom != null) btnWallCustom.requestFocus();
            }
        }).start();
    }

    /** Recorta y guarda la foto en segundo plano, y la pone de fondo. */
    private void applyWallpaperFile(File f) {
        if (wallPickInfo != null) wallPickInfo.setText("Preparando «" + f.getName() + "»…");
        new Thread(() -> {
            boolean ok;
            try { ok = WallpaperStore.importImage(this, f); } catch (Throwable t) { ok = false; }
            final boolean done = ok;
            runOnUiThread(() -> {
                if (done) {
                    getSharedPreferences("tvhome_prefs", MODE_PRIVATE).edit().putString("wallpaper_theme", "custom").apply();
                    customWallpaperStamp = -1;
                    updateWallpaper();
                    updateSettingsUI();
                    Toast.makeText(this, "Fondo cambiado", Toast.LENGTH_SHORT).show();
                    hideWallpaperPicker();
                } else {
                    Toast.makeText(this, "No pude abrir esa foto", Toast.LENGTH_LONG).show();
                    if (wallPickInfo != null) wallPickInfo.setText("No pude abrir «" + f.getName() + "». Prueba con otra.");
                }
            });
        }).start();
    }

    private void setTopBarStyle(boolean showText) {
        getSharedPreferences("tvhome_prefs", MODE_PRIVATE).edit().putBoolean("top_bar_show_text", showText).apply();
        applyTopBarStyle(showText);
        updateSettingsUI();
    }

    private void setPeekDepth(String depth) {
        peekDepthPref = depth;
        getSharedPreferences("tvhome_prefs", MODE_PRIVATE).edit().putString("dock_peek_depth", depth).apply();
        updatePeekOffset();
        if (isDockPeeking) {
            setDockPeek(true, true);
        }
        updateSettingsUI();
    }

    private void setWallpaperTheme(String theme) {
        getSharedPreferences("tvhome_prefs", MODE_PRIVATE).edit().putString("wallpaper_theme", theme).apply();
        updateWallpaper();
        updateSettingsUI();
    }
}
