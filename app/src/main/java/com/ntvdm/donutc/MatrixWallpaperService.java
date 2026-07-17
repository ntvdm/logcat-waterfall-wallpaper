package com.ntvdm.donutc;

import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.service.wallpaper.WallpaperService;
import android.util.Log;
import android.view.SurfaceHolder;

import java.io.BufferedInputStream;
import java.io.InputStream;
import java.util.Random;

public class MatrixWallpaperService extends WallpaperService {

    public static final String SHARED_PREFS_NAME = "matrix_wallpaper";

    private SharedPreferences prefs;

    private boolean logcatMode = true;
    private float speedMultiplier = 1.0f;

    @Override
    public Engine onCreateEngine() {
        return new MatrixEngine();
    }

    private class MatrixEngine extends Engine
            implements SharedPreferences.OnSharedPreferenceChangeListener {

        private static final long FRAME_DELAY_MS = 60; // 16fps is plenty
        private static final int LOG_BUFFER_CAPACITY = 4096;

        private final Handler handler = new Handler(Looper.getMainLooper());
        private final Paint headPaint = new Paint();
        private final Paint fadePaint = new Paint();
        private final Random random = new Random();

        private final Runnable drawRunner = new Runnable() {
            @Override
            public void run() {
                drawFrame();
            }
        };

        private boolean visible = false;
        private boolean sizeKnown = false;

        private float charWidth;
        private float charHeight;
        private int columns;
        private int rows;

        // per-column state
        private float[] dropRow;
        private float[] dropSpeed;

        // buffer fed by logcat shared with the reader thread
        private final char[] logBuffer = new char[LOG_BUFFER_CAPACITY];
        private volatile int logWritePos = 0;
        private volatile boolean haveLogData = false;

        private Thread logcatThread;
        private volatile boolean logcatRunning = false;

        MatrixEngine() {
            headPaint.setColor(Color.rgb(180, 255, 180)); // bright green/white head glyph
            headPaint.setTypeface(Typeface.MONOSPACE);
            headPaint.setAntiAlias(false);

            fadePaint.setColor(Color.BLACK);
            fadePaint.setAlpha(60); // trail fade amount - lower = longer trails
        }

        @Override
        public void onCreate(SurfaceHolder surfaceHolder) {
            super.onCreate(surfaceHolder);
            startLogcatReader();

            prefs = getSharedPreferences(
                    SHARED_PREFS_NAME,
                    MODE_PRIVATE);

            prefs.registerOnSharedPreferenceChangeListener(this);

            Log.i("MatrixSettings", "Settings opened");
            loadPreferences();
        }

        // the colours and other preferences cuz why
        private void loadPreferences() {

            String colour = prefs.getString("color", "green");
            logcatMode = prefs.getBoolean("logcat_mode", true);

            speedMultiplier =
                    prefs.getInt("speed", 100) / 100.0f;

            switch (colour) {

                case "red":
                    headPaint.setColor(Color.rgb(255,180,180));
                    break;

                case "blue":
                    headPaint.setColor(Color.rgb(180,220,255));
                    break;

                case "white":
                    headPaint.setColor(Color.WHITE);
                    break;

                case "pink":
                    headPaint.setColor(Color.rgb(255,170,220));
                    break;

                default:
                    headPaint.setColor(Color.rgb(180,255,180));
                    break;
            }
        }

        @Override
        public void onVisibilityChanged(boolean visible) {
            this.visible = visible;
            handler.removeCallbacks(drawRunner);
            if (visible)
                handler.post(drawRunner);
        }

        @Override
        public void onSurfaceChanged(SurfaceHolder holder, int format, int width, int height) {
            super.onSurfaceChanged(holder, format, width, height);
            setupGrid(width, height);
        }

        @Override
        public void onSharedPreferenceChanged(SharedPreferences sharedPreferences,
                                              String key) {
            loadPreferences();
        }

        @Override
        public void onDestroy() {
            handler.removeCallbacks(drawRunner);

            if (prefs != null)
                prefs.unregisterOnSharedPreferenceChangeListener(this);

            stopLogcatReader();

            super.onDestroy();
        }

        // picks the text size once per surface change instead of donut.c's per-frame
        // shrink-until-it-fits loop, which was a big chunk of the wasted work
        private void setupGrid(int width, int height) {
            float textSize = Math.max(10f, width / 40f); // roughly 40 columns across
            headPaint.setTextSize(textSize);

            Paint.FontMetrics fm = headPaint.getFontMetrics();
            charWidth = headPaint.measureText("0");
            charHeight = fm.descent - fm.ascent;

            columns = Math.max(1, (int) (width / charWidth));
            rows = Math.max(1, (int) (height / charHeight));

            dropRow = new float[columns];
            dropSpeed = new float[columns];
            for (int i = 0; i < columns; i++) {
                dropRow[i] = -random.nextInt(Math.max(1, rows));
                dropSpeed[i] = 0.3f + random.nextFloat() * 0.7f;
            }

            sizeKnown = true;
        }

        private void drawFrame() {
            SurfaceHolder holder = getSurfaceHolder();
            Canvas canvas = null;

            try {
                canvas = holder.lockCanvas();
                if (canvas != null && sizeKnown) {
                    // borrowed code from donut.c :))
                    canvas.drawRect(0, 0, canvas.getWidth(), canvas.getHeight(), fadePaint);
                    renderColumns(canvas);
                } else if (canvas != null) {
                    canvas.drawColor(Color.BLACK);
                }
            } finally {
                if (canvas != null)
                    holder.unlockCanvasAndPost(canvas);
            }

            handler.removeCallbacks(drawRunner);
            if (visible)
                handler.postDelayed(drawRunner, FRAME_DELAY_MS);
        }

        private void renderColumns(Canvas canvas) {
            Paint.FontMetrics fm = headPaint.getFontMetrics();

            for (int col = 0; col < columns; col++) {
                dropRow[col] += dropSpeed[col] * speedMultiplier;

                if (dropRow[col] > rows + 5) {
                    dropRow[col] = -random.nextInt(10);
                    dropSpeed[col] = 0.3f + random.nextFloat() * 0.7f;
                }

                if (dropRow[col] < 0)
                    continue;

                float x = col * charWidth;
                float y = dropRow[col] * charHeight - fm.ascent;

                canvas.drawText(String.valueOf(nextChar()), x, y, headPaint);
            }
        }


        private char nextChar() {

            if (logcatMode && haveLogData) {
                return logBuffer[random.nextInt(LOG_BUFFER_CAPACITY)];
            }

            return random.nextBoolean() ? '1' : '0';
        }


        // logcat handlin
        private void startLogcatReader() {
            logcatRunning = true;
            logcatThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    readLogcatLoop();
                }
            }, "matrix-logcat-reader");
            logcatThread.setDaemon(true);
            logcatThread.start();
        }

        private void stopLogcatReader() {
            logcatRunning = false;
            if (logcatThread != null)
                logcatThread.interrupt();
        }

        private final String[] LOGCAT_CANDIDATES = {
                "/system/bin/logcat",
                "/system/xbin/logcat",
                "logcat"
        };

        private void readLogcatLoop() {
            Process process = null;
            Exception lastError = null;

            for (String candidate : LOGCAT_CANDIDATES) {
                try {

                    process = Runtime.getRuntime().exec(new String[]{candidate, "-v", "raw"});
                    Log.i("MatrixWallpaper", "logcat started via " + candidate);
                    break;
                } catch (Exception e) {
                    lastError = e;
                }
            }

            if (process == null) {

                Log.e("MatrixWallpaper", "could not launch logcat", lastError);
                return;
            }

            try {
                InputStream in = new BufferedInputStream(process.getInputStream());

                int b;
                while (logcatRunning && (b = in.read()) != -1) {
                    char c = (char) b;
                    if (c == '0' || c == '1') {
                        pushChar(c);
                    } else if (c >= 32 && c < 127) {
                        // push printable ascii directly so the rain shows the actual log text
                        pushChar(c);
                    }
                    haveLogData = true;
                }

                // Log if log thing logs, else log it didnt log (log) :)
                Log.w("MatrixWallpaper", "logcat stream closed");
            } catch (Exception e) {

                Log.e("MatrixWallpaper", "logcat read failed", e);
            }
        }

        private synchronized void pushChar(char c) {
            logBuffer[logWritePos] = c;
            logWritePos = (logWritePos + 1) % LOG_BUFFER_CAPACITY;
        }
    }
}