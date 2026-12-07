package com.winlator.cmod.widget;

import android.app.ActivityManager;
import android.content.Context;
import android.graphics.Color;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.winlator.cmod.R;

import com.winlator.cmod.container.Container;
import com.winlator.cmod.core.GPUInformation;
import com.winlator.cmod.core.StringUtils;

import java.util.Locale;

import dev.kryvanta.virexon.FrametimeTracker;
import dev.kryvanta.virexon.VirexonTelemetry;

public class FrameRating extends FrameLayout implements Runnable {
    private Context context;
    private long lastTime = 0;
    private int frameCount = 0;
    private float lastFPS = 0;
    private long lastTelemetryMs = 0;
    private final FrametimeTracker frametimeTracker = new FrametimeTracker();
    private VirexonTelemetry.Snapshot lastTelemetry;
    private String renderer = null;
    private String gpuName = null;
    private String totalRAM = null;
    private final TextView tvFPS;
    private final TextView tvRenderer;
    private final TextView tvGPU;
    private final TextView tvRAM;
    private final TextView tvThermal;

    public FrameRating(Context context, Container container) {
        this(context, container, null);
    }

    public FrameRating(Context context, Container container, AttributeSet attrs) {
        this(context, container, attrs, 0);
    }

    public FrameRating(Context context, Container container, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        this.context = context;
        View view = LayoutInflater.from(context).inflate(R.layout.frame_rating, this, false);
        tvFPS = view.findViewById(R.id.TVFPS);
        tvRenderer = view.findViewById(R.id.TVRenderer);
        tvGPU = view.findViewById(R.id.TVGPU);
        tvRAM = view.findViewById(R.id.TVRAM);
        tvThermal = view.findViewById(R.id.TVThermal);
        totalRAM = getTotalRAM();
        addView(view);
    }
    
    private String getTotalRAM() {
        String totalRAM = "";
        ActivityManager activityManager = (ActivityManager)context.getSystemService(Context.ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo memoryInfo = new ActivityManager.MemoryInfo();
        activityManager.getMemoryInfo(memoryInfo);
        totalRAM = StringUtils.formatBytes(memoryInfo.totalMem);
        return totalRAM;
    }
    
    private String getAvailableRAM() {
        String availableRAM = "";
        ActivityManager activityManager = (ActivityManager)context.getSystemService(Context.ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo memoryInfo = new ActivityManager.MemoryInfo();
        activityManager.getMemoryInfo(memoryInfo);
        long usedMem = memoryInfo.totalMem - memoryInfo.availMem;
        availableRAM = StringUtils.formatBytes(usedMem, false);
        return availableRAM;
    }
    
    public void reset() {
        Log.d("FrameRating", "Resetting FrameRating");
        renderer = null;
        gpuName = null;
        lastFPS = 0;
        lastTelemetryMs = 0;
        lastTelemetry = null;
        frametimeTracker.reset();
    }

    public void setRenderer(String renderer) {
        this.renderer = renderer;
    }

    public void setGpuName (String gpuName) {
        this.gpuName = gpuName;
    }

    public void update() {
        long time = SystemClock.elapsedRealtime();
        frametimeTracker.recordFrame(time);
        if (lastTime == 0) lastTime = time;
        if (time >= lastTime + 500) {
            lastFPS = ((float)(frameCount * 1000) / (time - lastTime));
            if (time - lastTelemetryMs >= 2000L) {
                lastTelemetryMs = time;
                lastTelemetry = VirexonTelemetry.sample(context);
            }
            post(this);
            lastTime = time;
            frameCount = 0;
        }
        frameCount++;
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(this);
        super.onDetachedFromWindow();
    }

    @Override
    public void run() {
        if (getVisibility() == GONE) setVisibility(View.VISIBLE);
        float avgMs = frametimeTracker.getAverageFrameTimeMs();
        float low1Pct = frametimeTracker.getOnePercentLowFps();
        if (avgMs > 0f) {
            tvFPS.setText(String.format(Locale.ENGLISH, "%.1f | 1%% %.1f | %.1f ms", lastFPS, low1Pct, avgMs));
        } else {
            tvFPS.setText(String.format(Locale.ENGLISH, "%.1f", lastFPS));
        }
        if (renderer != null)
            tvRenderer.setText(renderer);
        else
            tvRenderer.setText("OpenGL");
        if (gpuName != null)
            tvGPU.setText(gpuName);
        else
            tvGPU.setText(GPUInformation.getRenderer());
        tvRAM.setText(getAvailableRAM() + " GB Used / " + totalRAM + " Total");
        if (tvThermal != null && lastTelemetry != null) {
            if (lastTelemetry.batteryTempC != null) {
                String label = String.format(Locale.ENGLISH, "%.1f C", lastTelemetry.batteryTempC);
                if (lastTelemetry.thermalLevel == VirexonTelemetry.ThermalLevel.HOT) {
                    tvThermal.setText(label + " HOT");
                    tvThermal.setTextColor(Color.parseColor("#EF4444"));
                } else if (lastTelemetry.thermalLevel == VirexonTelemetry.ThermalLevel.WARM) {
                    tvThermal.setText(label + " WARM");
                    tvThermal.setTextColor(Color.parseColor("#F59E0B"));
                } else {
                    tvThermal.setText(label);
                    tvThermal.setTextColor(Color.parseColor("#22C55E"));
                }
            } else {
                tvThermal.setText("OK");
                tvThermal.setTextColor(Color.WHITE);
            }
        }
    }
}